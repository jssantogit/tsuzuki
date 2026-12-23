package tachiyomi.domain.tsuzuki.catalog.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole

/**
 * Synthetic replay through the actual catalog and search presentation functions.
 * IDs below are fixtures, not claims about any live provider.
 */
class CatalogSearchIdentityReplayTest {
    private val original = CatalogItem(
        provider = "kitsu",
        providerId = "fixture-k",
        title = "Fixture work",
        format = CatalogItemFormat.MANGA,
        startDate = "2001-04-03",
        authors = listOf("Fixture Author"),
        externalIds = mapOf("mal" to "101"),
    )
    private val peer = original.copy(
        provider = "bangumi",
        providerId = "fixture-b",
        externalIds = mapOf("kitsu" to "fixture-k", "mal" to "202"),
    )

    @Test
    fun `verified identity conflict survives both search presentation stages regardless of provider order`() {
        listOf(listOf(original, peer), listOf(peer, original)).forEach { raw ->
            val expected = raw.map { it.provider to it.providerId }
            collapseCorroboratedSearchDuplicates(raw).map { it.provider to it.providerId } shouldBe expected

            val base = mergeCatalogItemsByVerifiedIdentity(raw)
            base.map { it.provider to it.providerId } shouldBe expected
            base.all { it.externalIds == mapOf(it.provider to it.providerId) } shouldBe true
            base.all { it.hasIdentityConflict } shouldBe true

            collapseCorroboratedSearchDuplicates(base).map { it.provider to it.providerId } shouldBe expected
            applySearchDuplicateEvidence(base, emptyMap(), collapse = true)
                .map { it.provider to it.providerId } shouldBe expected
        }
    }

    @Test
    fun `quarantined row cannot recover a conflicting crosswalk on a subsequent merge`() {
        val base = mergeCatalogItemsByVerifiedIdentity(listOf(original, peer))
        val late = base.first().copy(externalIds = mapOf("bangumi" to "fixture-b"))
        val result = mergeCatalogItemsByVerifiedIdentity(listOf(late, base.last()))
        result shouldBe base
        result.all { it.hasIdentityConflict } shouldBe true
    }

    @Test
    fun `unconnected clean identity group is not contaminated by conflict`() {
        val cleanA = original.copy(providerId = "independent-k", externalIds = mapOf("mal" to "303"))
        val cleanB = peer.copy(
            providerId = "independent-b",
            externalIds = mapOf("kitsu" to "independent-k", "mal" to "303"),
        )
        val result = mergeCatalogItemsByVerifiedIdentity(listOf(original, peer, cleanA, cleanB))
        result.size shouldBe 3
        result.take(2).all { it.hasIdentityConflict } shouldBe true
        result.last().hasIdentityConflict shouldBe false
        result.last().externalIds["mal"] shouldBe "303"
    }

    @Test
    fun `explicit bilingual credit preserves full Latin pseudonym without dropping role qualifiers`() {
        val mal = CatalogItem(
            "mal",
            "130832",
            "Your Throne",
            format = CatalogItemFormat.MANHWA,
            startDate = "2020-01-06",
            authors = listOf("SAM"),
        )
        val updates = mal.copy(
            provider = "mangaupdates",
            providerId = "48943800313",
            startDate = "2020",
            authors = listOf("Sam (삼)"),
        )
        collapseCorroboratedSearchDuplicates(listOf(mal, updates)) shouldBe listOf(mal)
        mergeCatalogItemsByVerifiedIdentity(listOf(mal, updates)).size shouldBe 2
        listOf("Sam (II)", "Sam (Script)", "Sam (Other)", "Sam (삼) extra", "Samuel (삼)").forEach { name ->
            creatorComparisonKeys(name).contains("sam") shouldBe false
        }
    }

    @Test
    fun `complete romanized creator variants corroborate published title and year without minting IDs`() {
        val mal = CatalogItem(
            "mal",
            "113835",
            "Biao Ren",
            titles = mapOf("en" to "Blades of the Guardians"),
            format = CatalogItemFormat.MANHUA,
            startDate = "2015-07-01",
            authors = listOf("Xianzhe Xu"),
        )
        val updates = mal.copy(
            provider = "mangaupdates",
            providerId = "49248866774",
            title = "Blades of the Guardians",
            startDate = "2015",
            authors = listOf("Xu Xian Zhe"),
        )
        collapseCorroboratedSearchDuplicates(listOf(mal, updates)) shouldBe listOf(mal)
        mergeCatalogItemsByVerifiedIdentity(listOf(mal, updates)).size shouldBe 2
        val korean = mal.copy(title = "Fixture work", titles = emptyMap(), authors = listOf("Roeun Yeo"))
        val koreanPeer = korean.copy(provider = "mangaupdates", authors = listOf("yeoroeun"))
        collapseCorroboratedSearchDuplicates(listOf(korean, koreanPeer)) shouldBe listOf(korean)
        listOf("Xu", "Xu X. Z.", "Xu Xian", "Xu Xian Li").forEach { unrelated ->
            val wrong = updates.copy(authors = listOf(unrelated))
            collapseCorroboratedSearchDuplicates(listOf(mal, wrong)).size shouldBe 2
        }
    }

    @Test
    fun `adjacent Kitsu dates require an explicit MAL mapping and corroborated chapter extent`() {
        val mal = CatalogItem(
            "mal",
            "134678",
            "A Business Proposal",
            format = CatalogItemFormat.MANHWA,
            startDate = "2018-09-19",
            chapterCount = 124,
            volumeCount = 10,
            authors = listOf("Haehwa"),
        )
        val shikimori = mal.copy(
            provider = "shikimori",
            volumeCount = null,
            externalIds = mapOf("mal" to mal.providerId),
        )
        val kitsu = mal.copy(
            provider = "kitsu",
            providerId = "54768",
            startDate = "2018-09-18",
            externalIds = mapOf("mal" to mal.providerId),
            authors = emptyList(),
        )
        conflictsSearchPublicationDate(mal, kitsu) shouldBe true
        conflictsVerifiedPublicationDate(mal, kitsu) shouldBe false
        conflictsVerifiedPublicationDate(kitsu, shikimori) shouldBe false
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(mal, shikimori, kitsu)).single().let { merged ->
            merged.hasIdentityConflict shouldBe false
            merged.startDate shouldBe mal.startDate
            merged.externalIds["kitsu"] shouldBe "54768"
        }
        listOf(
            kitsu.copy(externalIds = emptyMap()),
            kitsu.copy(externalIds = mapOf("mal" to "wrong")),
            kitsu.copy(chapterCount = null),
            kitsu.copy(chapterCount = 16),
            kitsu.copy(volumeCount = 2),
            kitsu.copy(startDate = "2018-08-19"),
            kitsu.copy(startDate = "2018-09-00"),
            kitsu.copy(title = "A Business Proposal Omakes"),
            kitsu.copy(format = CatalogItemFormat.NOVEL),
            kitsu.copy(authors = listOf("Unrelated author")),
            kitsu.copy(hasIdentityConflict = true),
        ).forEach { candidate ->
            conflictsVerifiedPublicationDate(mal, candidate) shouldBe true
        }
    }

    @Test
    fun `explicit Kitsu AniList mapping with a shared creator tolerates missing peer extent`() {
        val mal = CatalogItem(
            "mal",
            "106204",
            "Majo to Yajuu",
            titles = mapOf("en" to "The Witch and the Beast", "ja" to "魔女と野獣"),
            format = CatalogItemFormat.MANGA,
            authors = listOf("Kousuke Satake"),
            artists = listOf("Kousuke Satake"),
            startDate = "2016-11-05",
            chapterCount = 58,
            volumeCount = 10,
        )
        val ani = mal.copy(
            provider = "anilist",
            providerId = "100109",
            externalIds = mapOf("mal" to mal.providerId),
            startDate = "2016-11-06",
            chapterCount = null,
            volumeCount = null,
        )
        val kitsu = mal.copy(
            provider = "kitsu",
            providerId = "48816",
            externalIds = mapOf("mal" to mal.providerId, "anilist" to ani.providerId),
        )
        conflictsVerifiedPublicationDate(kitsu, ani) shouldBe false
        val shiki = mal.copy(provider = "shikimori", externalIds = mapOf("mal" to mal.providerId))
        val hikka = mal.copy(
            provider = "hikka",
            providerId = "majo-to-yajuu-691082",
            externalIds = mapOf("mal" to mal.providerId),
            authors = emptyList(),
            artists = emptyList(),
        )
        val native = listOf(mal, kitsu, ani, shiki, hikka)
        val details = native.associateBy { it.provider to it.providerId }
        val recovered = recoverVerifiedCatalogIdentity(native.map { it.withQuarantinedIdentity() }, details)
        recovered?.externalIds shouldBe native.associate { it.provider to it.providerId }
        recovered?.hasIdentityConflict shouldBe false
        listOf(
            ani.copy(chapterCount = 1, endDate = "2016-11-01"),
            ani.copy(volumeCount = 2),
            ani.copy(authors = listOf("Another creator"), artists = listOf("Another artist")),
            ani.copy(authors = emptyList(), artists = emptyList()),
            ani.copy(startDate = "2016-11-07"),
            ani.copy(providerId = "other"),
        ).forEach { conflictsVerifiedPublicationDate(kitsu, it) shouldBe true }
        conflictsVerifiedPublicationDate(kitsu.copy(externalIds = mapOf("mal" to mal.providerId)), ani) shouldBe true
    }

    @Test
    fun `adjacent date exception requires shared MAL and preserves Kitsu extent requirement with Hikka`() {
        val hikka = CatalogItem(
            "hikka",
            "h1",
            "Example Work",
            format = CatalogItemFormat.MANHWA,
            startDate = "2020-01-01",
            externalIds = mapOf("mal" to "m1"),
        )
        val kitsu = hikka.copy(provider = "kitsu", providerId = "k1", startDate = "2020-01-02")
        listOf(hikka to kitsu, kitsu to hikka).forEach { (a, b) ->
            conflictsVerifiedPublicationDate(a, b) shouldBe true
            conflictsVerifiedPublicationDate(a.copy(chapterCount = 10), b.copy(chapterCount = 10)) shouldBe false
        }
        val mappedHikka = hikka.copy(externalIds = mapOf("anilist" to "a1"), chapterCount = 10)
        val mappedKitsu = kitsu.copy(externalIds = mapOf("anilist" to "a1"), chapterCount = 10)
        conflictsVerifiedPublicationDate(mappedHikka, mappedKitsu) shouldBe true
    }

    @Test
    fun `Hikka one day publication variants require its exact MAL crosswalk and compatible work evidence`() {
        val mal = CatalogItem(
            "mal",
            "11514",
            "Otoyomegatari",
            titles = mapOf("en" to "A Bride's Story"),
            format = CatalogItemFormat.MANGA,
            startDate = "2008-10-14",
        )
        val hikka = mal.copy(
            provider = "hikka",
            providerId = "otoyomegatari-fixture",
            title = "Otoyomegatari",
            startDate = "2008-10-13",
            externalIds = mapOf("mal" to "11514"),
        )
        conflictsSearchPublicationDate(mal, hikka) shouldBe true
        conflictsVerifiedPublicationDate(mal, hikka) shouldBe false
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(mal, hikka)).single().let { merged ->
            merged.hasIdentityConflict shouldBe false
            merged.startDate shouldBe mal.startDate
            merged.externalIds["hikka"] shouldBe hikka.providerId
        }
        val malWithExtent = mal.copy(chapterCount = 120, volumeCount = 10, authors = listOf("Creator"))
        val hikkaWithExtent = hikka.copy(chapterCount = 120, volumeCount = 10, authors = listOf("Creator"))
        conflictsVerifiedPublicationDate(malWithExtent, hikkaWithExtent) shouldBe false
        val partialHikka = hikkaWithExtent.copy(chapterCount = 10)
        conflictsVerifiedPublicationDate(malWithExtent, partialHikka) shouldBe false
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(malWithExtent, partialHikka)).single()
            .hasIdentityConflict shouldBe false
        conflictsVerifiedPublicationDate(
            malWithExtent,
            partialHikka.copy(authors = emptyList()),
        ) shouldBe true
        listOf(
            hikka.copy(externalIds = emptyMap()),
            hikka.copy(externalIds = mapOf("mal" to "wrong")),
            hikka.copy(startDate = "2008-10-12"),
            hikka.copy(startDate = "2009-10-13"),
            hikka.copy(format = CatalogItemFormat.NOVEL),
            hikkaWithExtent.copy(chapterCount = 10, startDate = "2008-10-12"),
            hikkaWithExtent.copy(chapterCount = 10, volumeCount = 2),
            hikkaWithExtent.copy(volumeCount = 2),
            hikkaWithExtent.copy(authors = listOf("Unrelated creator")),
            hikka.copy(title = "Unrelated title", titles = emptyMap()),
        ).forEach { candidate ->
            conflictsVerifiedPublicationDate(malWithExtent, candidate) shouldBe true
        }

        val kitsu = hikka.copy(provider = "kitsu", providerId = "fixture-kitsu")
        conflictsVerifiedPublicationDate(mal, kitsu) shouldBe true
        val kitsuWithMatchingExtent = kitsu.copy(chapterCount = 120)
        conflictsVerifiedPublicationDate(malWithExtent, kitsuWithMatchingExtent) shouldBe false
        val anilistKitsu = kitsuWithMatchingExtent.copy(externalIds = mapOf("anilist" to "104283"))
        val anilistMal = malWithExtent.copy(externalIds = mapOf("anilist" to "104283"))
        conflictsVerifiedPublicationDate(anilistMal, anilistKitsu) shouldBe false
        conflictsVerifiedPublicationDate(malWithExtent, kitsuWithMatchingExtent.copy(externalIds = emptyMap())) shouldBe
            true
    }

    @Test
    fun `adjacent AniList dates need exact MAL crosswalk and same-role creator evidence`() {
        // Smoke6 native detail facts, not a synthetic date correction.
        val mal = CatalogItem(
            "mal",
            "106204",
            "Majo to Yajuu",
            titles = mapOf("en" to "The Witch and the Beast"),
            format = CatalogItemFormat.MANGA,
            authors = listOf("Kousuke Satake"),
            artists = listOf("Kousuke Satake"),
            startDate = "2016-11-05",
            chapterCount = 58,
            volumeCount = 10,
        )
        val ani = mal.copy(
            provider = "anilist",
            providerId = "100109",
            externalIds = mapOf("mal" to "106204"),
            startDate = "2016-11-06",
            chapterCount = null,
            volumeCount = null,
        )
        val shikimori = mal.copy(provider = "shikimori", externalIds = mapOf("mal" to "106204"))
        conflictsSearchPublicationDate(mal, ani) shouldBe true
        conflictsVerifiedPublicationDate(mal, ani) shouldBe false
        conflictsVerifiedPublicationDate(ani, shikimori) shouldBe false
        val merged = mergeSearchCatalogItemsByVerifiedIdentity(listOf(mal, shikimori, ani)).single()
        merged.hasIdentityConflict shouldBe false
        merged.startDate shouldBe mal.startDate
        merged.externalIds shouldBe mapOf("mal" to "106204", "shikimori" to "106204", "anilist" to "100109")

        val moreChapters = ani.copy(chapterCount = 100)
        conflictsVerifiedPublicationDate(mal, moreChapters) shouldBe false
        conflictsVerifiedPublicationDate(moreChapters, shikimori) shouldBe false
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(mal, shikimori, moreChapters)).single()
            .hasIdentityConflict shouldBe false
        val refused = listOf(
            ani.copy(externalIds = emptyMap()),
            ani.copy(externalIds = mapOf("mal" to "other")),
            ani.copy(startDate = "2016-11-07"),
            ani.copy(startDate = "2016-12-06"),
            ani.copy(startDate = "2016-11-00"),
            ani.copy(authors = emptyList(), artists = emptyList()),
            ani.copy(authors = listOf("Other"), artists = mal.artists),
            ani.copy(chapterCount = 100, authors = emptyList(), artists = emptyList()),
            ani.copy(chapterCount = 100, volumeCount = 5),
            ani.copy(volumeCount = 5),
            ani.copy(title = "Majo to Yajuu Sequel", titles = emptyMap()),
            ani.copy(format = CatalogItemFormat.ONE_SHOT),
        )
        refused.forEach { candidate ->
            conflictsVerifiedPublicationDate(mal, candidate) shouldBe true
        }
        val thirdParty = mal.copy(provider = "bangumi", providerId = "other", externalIds = mapOf("mal" to "106204"))
        conflictsVerifiedPublicationDate(ani, thirdParty) shouldBe true

        val business = mal.copy(
            providerId = "134678",
            title = "A Business Proposal",
            titles = emptyMap(),
            format = CatalogItemFormat.MANHWA,
            startDate = "2018-09-19",
            chapterCount = 124,
            volumeCount = 10,
            authors = listOf("Haehwa"),
            artists = listOf("NARAK"),
        )
        val businessAni = business.copy(
            provider = "anilist",
            providerId = "110095",
            startDate = "2018-09-18",
            externalIds = mapOf("mal" to "134678"),
            authors = listOf("Haehwa", "Deulkkae"),
        )
        val businessKitsu = business.copy(
            provider = "kitsu",
            providerId = "54768",
            startDate = "2018-09-18",
            externalIds = mapOf("mal" to "134678", "anilist" to "110095"),
            authors = emptyList(),
            artists = emptyList(),
        )
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(business, businessAni, businessKitsu)).single().let {
            it.hasIdentityConflict shouldBe false
            it.externalIds shouldBe mapOf("mal" to "134678", "anilist" to "110095", "kitsu" to "54768")
            it.startDate shouldBe business.startDate
        }
    }

    @Test
    fun `adjacent date exceptions reject quarantined and contradictory retained identities`() {
        val mal = CatalogItem(
            "mal",
            "m1",
            "Example Work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator"),
            country = "JP",
            startDate = "2020-01-01",
        )
        val ani = mal.copy(
            provider = "anilist",
            providerId = "a1",
            externalIds = mapOf("mal" to "m1"),
            startDate = "2020-01-02",
        )
        conflictsVerifiedPublicationDate(mal, ani) shouldBe false
        val refused = listOf(
            ani.copy(identityConflict = true),
            ani.copy(country = "KR"),
            ani.copy(
                identityEvidence = listOf(CatalogIdentityEvidence("anilist", "a1", "mal", "m2")),
            ),
            ani.copy(
                metadataEvidence = listOf(CatalogMetadataEvidence("anilist", "a1", CatalogItemFormat.MANGA, "KR")),
            ),
        )
        refused.forEach { candidate ->
            conflictsVerifiedPublicationDate(mal, candidate) shouldBe true
            conflictsVerifiedPublicationDate(candidate, mal) shouldBe true
        }
        val conflictingMal = mal.copy(externalIds = mapOf("kitsu" to "k1"))
        val conflictingAni = ani.copy(externalIds = ani.externalIds + ("kitsu" to "k2"))
        conflictsVerifiedPublicationDate(conflictingMal, conflictingAni) shouldBe true
    }

    @Test
    fun `adjacent Kitsu date uses only a native AniList MAL bridge inside exact identity group`() {
        val mal = CatalogItem(
            "mal",
            "162043",
            "The Crown Princess Scandal",
            format = CatalogItemFormat.MANHWA,
            authors = listOf("Jeonghyeon"),
            artists = listOf("Kitrow"),
            startDate = "2021-10-29",
            chapterCount = 89,
        )
        val ani = mal.copy(
            provider = "anilist",
            providerId = "147567",
            externalIds = mapOf("mal" to mal.providerId),
            authors = listOf("Jeong-Hyeon", "KITROW"),
            artists = listOf("KITROW"),
        )
        val kitsu = mal.copy(
            provider = "kitsu",
            providerId = "67921",
            externalIds = mapOf("anilist" to ani.providerId, "mangaupdates" to "66696614576"),
            startDate = "2021-10-30",
            authors = emptyList(),
            artists = emptyList(),
        )
        conflictsVerifiedPublicationDate(mal, kitsu) shouldBe true
        conflictsVerifiedPublicationDate(ani, kitsu) shouldBe false
        val rows = listOf(mal, ani, kitsu)
        conflictsVerifiedPublicationDateInIdentityGroup(mal, kitsu, rows) shouldBe false
        val hikka = mal.copy(
            provider = "hikka",
            providerId = "the-crown-princess-scandal-bbd7d6",
            externalIds = mapOf("mal" to mal.providerId),
            authors = emptyList(),
            artists = emptyList(),
        )
        val bridgedRows = listOf(mal, ani, kitsu, hikka)
        conflictsVerifiedPublicationDateInIdentityGroup(kitsu, hikka, bridgedRows) shouldBe false
        conflictsVerifiedPublicationDateInIdentityGroup(
            kitsu,
            hikka,
            listOf(ani, kitsu, hikka),
        ) shouldBe true
        conflictsVerifiedPublicationDateInIdentityGroup(
            kitsu,
            hikka.copy(externalIds = mapOf("mal" to "wrong")),
            bridgedRows,
        ) shouldBe true
        conflictsVerifiedPublicationDateInIdentityGroup(
            kitsu,
            hikka.copy(chapterCount = 90),
            bridgedRows,
        ) shouldBe true
        conflictsVerifiedPublicationDateInIdentityGroup(
            kitsu,
            hikka.copy(startDate = "2021-10-28"),
            bridgedRows,
        ) shouldBe true
        mergeSearchCatalogItemsByVerifiedIdentity(rows).single().let {
            it.externalIds shouldBe mapOf(
                "mal" to "162043",
                "anilist" to "147567",
                "kitsu" to "67921",
                "mangaupdates" to "66696614576",
            )
            it.hasIdentityConflict shouldBe false
            it.startDate shouldBe mal.startDate
        }
        val wrongBridge = listOf(
            ani.copy(identityConflict = true),
            ani.copy(externalIds = ani.externalIds + ("mangaupdates" to "other")),
            ani.copy(externalIds = emptyMap()),
            ani.copy(externalIds = mapOf("mal" to "other")),
            ani.copy(chapterCount = 90),
            ani.copy(authors = listOf("Other")),
            ani.copy(startDate = "2021-10-31"),
            ani.copy(format = CatalogItemFormat.NOVEL),
            ani.copy(hasIdentityConflict = true),
        )
        wrongBridge.forEach { bridge ->
            conflictsVerifiedPublicationDateInIdentityGroup(mal, kitsu, listOf(mal, bridge, kitsu)) shouldBe true
        }
        conflictsVerifiedPublicationDateInIdentityGroup(mal, kitsu, listOf(mal, kitsu)) shouldBe true
        conflictsVerifiedPublicationDateInIdentityGroup(mal, kitsu.copy(chapterCount = null), rows) shouldBe true
        conflictsVerifiedPublicationDateInIdentityGroup(mal, kitsu.copy(startDate = "2021-10-31"), rows) shouldBe true

        // Replay the full quarantined native group seen in Smoke6, including
        // the MAL aliases and MangaUpdates claim carried by Kitsu.
        val shiki = mal.copy(
            provider = "shikimori",
            externalIds = mapOf("mal" to mal.providerId),
        )
        val updates = mal.copy(
            provider = "mangaupdates",
            providerId = "66696614576",
            startDate = "2021",
            chapterCount = null,
            authors = listOf("Jeonghyeon", "KITROW"),
            artists = listOf("KITROW"),
        )
        val native = listOf(mal, shiki, hikka, ani, kitsu, updates)
        val details = native.associateBy { it.provider to it.providerId }
        val quarantined = native.map { item ->
            item.copy(
                hasIdentityConflict = true,
                identityConflict = true,
                externalIds = mapOf(item.provider to item.providerId),
            )
        }
        val recovered = requireNotNull(recoverVerifiedCatalogIdentity(quarantined, details))
        recovered.hasIdentityConflict shouldBe false
        recovered.externalIds shouldBe native.associate { it.provider to it.providerId }
        recovered.startDate shouldBe mal.startDate
        recoverVerifiedCatalogIdentity(quarantined, details - ("anilist" to ani.providerId)) shouldBe null
    }

    @Test
    fun `The Kings Avatar adaptations and same provider Blue Period records remain distinct`() {
        val kingMal = CatalogItem(
            "mal",
            "118730",
            "The King's Avatar",
            format = CatalogItemFormat.MANHUA,
            startDate = "2015-09-10",
            externalIds = mapOf("mal" to "118730"),
        )
        val kingHikka = kingMal.copy(
            provider = "hikka",
            providerId = "the-kings-avatar-fixture",
            startDate = "2015-09-09",
            externalIds = mapOf("mal" to "118730"),
        )
        val kingKitsu = kingMal.copy(
            provider = "kitsu",
            providerId = "57441",
            startDate = "2020-08-08",
            externalIds = mapOf("anilist" to "117000"),
        )
        val reconciledKing = mergeSearchCatalogItemsByVerifiedIdentity(listOf(kingMal, kingHikka, kingKitsu))
        reconciledKing.size shouldBe 2
        reconciledKing.any { it.provider == "kitsu" && it.providerId == "57441" } shouldBe true
        collapseCorroboratedSearchDuplicates(reconciledKing).size shouldBe 2

        val blueMain = CatalogItem(
            "mal",
            "107931",
            "Blue Period",
            format = CatalogItemFormat.MANGA,
            startDate = "2017-06-24",
            authors = listOf("Tsubasa Yamaguchi"),
        )
        val blueCollision = blueMain.copy(
            providerId = "2310",
            startDate = "2000-01-01",
            authors = listOf("Shiuko Kano"),
        )
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(blueMain, blueCollision)).size shouldBe 2
        collapseCorroboratedSearchDuplicates(listOf(blueMain, blueCollision)) shouldBe
            listOf(blueMain, blueCollision)
    }

    @Test
    fun `native details corroborate the principal edition without absorbing a same title extras record`() {
        val main = CatalogItem(
            "mal",
            "87844",
            "The Fable",
            format = CatalogItemFormat.MANGA,
            startDate = "2014-11-01",
            chapterCount = 240,
        )
        val peer = main.copy(provider = "shikimori")
        val extras = main.copy(
            providerId = "161696",
            titles = mapOf("alias" to "The Fable Omakes"),
            startDate = "2018-03-06",
            chapterCount = 16,
        )
        val rows = listOf(main, peer, extras)
        val detail = peer.copy(externalIds = mapOf("mal" to "87844"))
        val details = mapOf((peer.provider to peer.providerId) to detail)
        val projected = applySearchDuplicateEvidenceWithGroups(rows, details, collapse = true)
        projected.items.map(CatalogItem::providerId) shouldBe listOf("87844", "161696")
        projected.groups.single().suppressed.map(CatalogItem::provider) shouldBe listOf("shikimori")
        projected.items.first().externalIds shouldBe emptyMap()

        val sparseRival = extras.copy(startDate = null, chapterCount = null, titles = emptyMap())
        applySearchDuplicateEvidenceWithGroups(
            listOf(main, peer, sparseRival),
            details,
            collapse = true,
        ).items.size shouldBe 3
    }

    @Test
    fun `one contradicted crosswalk cannot poison an independently anchored native pair`() {
        val mal = CatalogItem(
            "mal",
            "148467",
            "Smoking Behind the Supermarket with You",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Jinushi"),
            startDate = "2022-07-25",
            externalIds = mapOf("kitsu" to "64430", "shikimori" to "148467"),
            scores = listOf(CatalogScore("mal", 8.0), CatalogScore("kitsu", 9.0)),
        )
        val shikimori = mal.copy(
            provider = "shikimori",
            externalIds = mapOf("mal" to "148467"),
            scores = listOf(CatalogScore("shikimori", 8.0)),
        )
        val kitsu = mal.copy(
            provider = "kitsu",
            providerId = "64430",
            startDate = "2022-08-25",
            externalIds = mapOf("mal" to "148467"),
            scores = listOf(CatalogScore("kitsu", 9.0)),
        )
        val rows = listOf(mal, shikimori, kitsu)
        rows.indices.forEach { offset ->
            val ordered = rows.drop(offset) + rows.take(offset)
            val result = mergeSearchCatalogItemsByVerifiedIdentity(ordered)
            result.size shouldBe 2
            val clean = result.single { !it.hasIdentityConflict }
            clean.externalIds shouldBe mapOf("mal" to "148467", "shikimori" to "148467")
            clean.scores.map { it.provider }.toSet() shouldBe setOf("mal", "shikimori")
            val quarantined = result.single { it.hasIdentityConflict }
            quarantined.externalIds shouldBe mapOf("kitsu" to "64430")
        }

        // Without a separately corroborated peer there is no recovery.
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(mal, kitsu)).all(CatalogItem::hasIdentityConflict) shouldBe
            true
    }

    @Test
    fun `verified native details fill missing bibliography before exact consolidation`() {
        val mal = CatalogItem(
            "mal",
            "42",
            "Fixture work",
            format = CatalogItemFormat.MANHWA,
            startDate = "2018-09-19",
            chapterCount = 124,
            authors = listOf("Creator"),
        )
        val kitsu = mal.copy(
            provider = "kitsu",
            providerId = "99",
            startDate = "2018-09-18",
            chapterCount = null,
            authors = emptyList(),
        )
        val detail = kitsu.copy(
            chapterCount = 124,
            authors = listOf("Creator"),
            externalIds = mapOf("mal" to "42"),
        )
        val key = kitsu.provider to kitsu.providerId
        val reconciled = reconcileNativeCatalogDetailIdentities(listOf(mal, kitsu), mapOf(key to detail))
        reconciled.last().chapterCount shouldBe 124
        reconciled.last().authors shouldBe listOf("Creator")
        mergeSearchCatalogItemsByVerifiedIdentity(reconciled).single().externalIds["kitsu"] shouldBe "99"

        val credited = kitsu.copy(authors = listOf("Another creator"))
        val mismatch = reconcileNativeCatalogDetailIdentities(listOf(credited), mapOf(key to detail)).single()
        mismatch.hasIdentityConflict shouldBe true
        mismatch.externalIds shouldBe mapOf("kitsu" to "99")
    }

    @Test
    fun `quarantine recovery retains separately verified editions without selecting one for reading`() {
        val principal = CatalogItem(
            "mal",
            "87844",
            "The Fable",
            format = CatalogItemFormat.MANGA,
            startDate = "2014-11-01",
            chapterCount = 240,
        )
        val peer = principal.copy(provider = "shikimori", externalIds = mapOf("mal" to "87844"))
        val extras = principal.copy(
            providerId = "161696",
            chapterCount = 16,
            titles = mapOf("alias" to "The Fable Omakes"),
        )
        val extrasPeer = extras.copy(provider = "shikimori", externalIds = mapOf("mal" to "161696"))
        val native = listOf(principal, extras, peer, extrasPeer)
        val rows = native.map { it.withQuarantinedIdentity() }
        val details = native.associateBy { it.provider to it.providerId }

        recoverVerifiedCatalogIdentity(rows, details) shouldBe null
        val recovered = reconcileSearchIdentityGroupsAfterDetails(rows, details)
        recovered.map(CatalogItem::providerId) shouldBe listOf("87844", "161696")
        recovered.all { !it.hasIdentityConflict } shouldBe true
        recovered.map { it.externalIds["shikimori"] } shouldBe listOf("87844", "161696")

        // The principal has two freshly verified native records. The unavailable
        // supplement has an explicit edition alias and a different chapter count.
        // Recover only the principal; neither supplement record is authorized.
        val partialDetails = details - (extras.provider to extras.providerId)
        val partial = reconcileSearchIdentityGroupsAfterDetails(rows, partialDetails)
        partial.size shouldBe 3
        val principalOnly = partial.single { !it.hasIdentityConflict }
        principalOnly.externalIds shouldBe mapOf("mal" to "87844", "shikimori" to "87844")
        val unresolved = partial.filter(CatalogItem::hasIdentityConflict)
        unresolved.map { it.provider to it.providerId }.toSet() shouldBe
            setOf("mal" to "161696", "shikimori" to "161696")
        unresolved.all { it.externalIds == mapOf(it.provider to it.providerId) } shouldBe true

        // A sparse unavailable record is not independently distinguishable.
        val sparse = extras.copy(chapterCount = null, titles = emptyMap()).withQuarantinedIdentity()
        val sparseRows = rows.map { row ->
            if (row.provider == extras.provider && row.providerId == extras.providerId) sparse else row
        }
        val sparseResult = reconcileSearchIdentityGroupsAfterDetails(sparseRows, partialDetails)
        sparseResult.size shouldBe 4
        sparseResult.all(CatalogItem::hasIdentityConflict) shouldBe true

        // Even a known supplement cannot be excluded when its retained claims
        // compete with the proposed principal's freshly verified identity.
        val competing = extras.copy(externalIds = mapOf("shikimori" to "87844")).withQuarantinedIdentity()
        val competingRows = rows.map { row ->
            if (row.provider == extras.provider && row.providerId == extras.providerId) competing else row
        }
        val competingResult = reconcileSearchIdentityGroupsAfterDetails(competingRows, partialDetails)
        competingResult.size shouldBe 4
        competingResult.all(CatalogItem::hasIdentityConflict) shouldBe true

        val conflicting = extrasPeer.copy(externalIds = mapOf("mal" to "87844"))
        val changed = details + ((conflicting.provider to conflicting.providerId) to conflicting)
        val blocked = reconcileSearchIdentityGroupsAfterDetails(rows, changed)
        blocked.size shouldBe 4
        blocked.all(CatalogItem::hasIdentityConflict) shouldBe true
    }

    @Test
    fun `search recovery preserves independent rows and still rejects incomplete native evidence`() {
        val first = CatalogItem(
            "mal",
            "107931",
            "Blue Period",
            format = CatalogItemFormat.MANGA,
            startDate = "2017-06-24",
        )
        val second = first.copy(provider = "shikimori", externalIds = mapOf("mal" to first.providerId))
        val unrelated = first.copy(providerId = "other", title = "Unrelated work")
        val rows = listOf(first.withQuarantinedIdentity(), unrelated, second.withQuarantinedIdentity())
        val details = listOf(first, second).associateBy { it.provider to it.providerId }
        val recovered = reconcileSearchIdentityGroupsAfterDetails(rows, details)
        recovered.size shouldBe 2
        recovered.first().externalIds shouldBe mapOf("mal" to "107931", "shikimori" to "107931")
        recovered.last() shouldBe unrelated

        val partial = reconcileSearchIdentityGroupsAfterDetails(rows, details - (second.provider to second.providerId))
        partial.size shouldBe 3
        partial.first().hasIdentityConflict shouldBe true
        partial.last().hasIdentityConflict shouldBe true
    }

    @Test
    fun `fresh native details recover an entire quarantined identity only after exact replay`() {
        val mal = CatalogItem(
            "mal",
            "107931",
            "Blue Period",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Tsubasa Yamaguchi"),
            startDate = "2017-06-24",
        )
        val shikimori = mal.copy(provider = "shikimori", externalIds = mapOf("mal" to "107931"))
        val kitsu = mal.copy(provider = "kitsu", providerId = "49863", externalIds = mapOf("mal" to "107931"))
        val native = listOf(mal, shikimori, kitsu)
        val quarantined = native.map { it.withQuarantinedIdentity() }
        val details = native.associateBy { it.provider to it.providerId }

        val recovered = recoverVerifiedCatalogIdentity(quarantined, details)
        recovered?.hasIdentityConflict shouldBe false
        recovered?.externalIds shouldBe mapOf("mal" to "107931", "shikimori" to "107931", "kitsu" to "49863")
        quarantined.all(CatalogItem::hasIdentityConflict) shouldBe true

        val key = kitsu.provider to kitsu.providerId
        recoverVerifiedCatalogIdentity(quarantined, details - key) shouldBe null
        listOf(
            kitsu.copy(providerId = "wrong"),
            kitsu.copy(title = "Unrelated"),
            kitsu.copy(externalIds = mapOf("mal" to "999")),
            kitsu.copy(startDate = "2020-01-01"),
            kitsu.copy(hasIdentityConflict = true),
            kitsu.copy(authors = listOf("Unrelated creator")),
        ).forEach { rejected ->
            recoverVerifiedCatalogIdentity(quarantined, details + (key to rejected)) shouldBe null
        }
        recoverVerifiedCatalogIdentity(quarantined.take(1), details) shouldBe null
    }

    @Test
    fun `chapter count discrepancy retains direct published identity when independently corroborated`() {
        val mal = CatalogItem(
            provider = "mal",
            providerId = "9982",
            title = "Usogui",
            format = CatalogItemFormat.MANGA,
            status = CatalogItemStatus.COMPLETED,
            authors = listOf("Toshio Sako"),
            artists = listOf("Toshio Sako"),
            startDate = "2006-05-11",
            endDate = "2017-12-21",
            chapterCount = 541,
            volumeCount = 49,
        )
        val ani = mal.copy(
            provider = "anilist",
            providerId = "39982",
            externalIds = mapOf("mal" to mal.providerId),
            chapterCount = 539,
        )
        listOf(
            ani,
            ani.copy(chapterCount = 400),
            ani.copy(chapterCount = 160),
            // An independently corroborated one-day date variant is allowed, not a conflicting edition.
            ani.copy(startDate = "2006-05-12"),
            ani.copy(volumeCount = null),
            ani.copy(endDate = null),
            ani.copy(authors = emptyList()),
            ani.copy(provider = "kitsu"),
        ).forEach { candidate ->
            val rows = listOf(mal, candidate)
            listOf(rows, rows.reversed()).forEach { ordered ->
                val merged = mergeSearchCatalogItemsByVerifiedIdentity(ordered).single()
                merged.hasIdentityConflict shouldBe false
                merged.externalIds shouldBe mapOf("mal" to "9982", candidate.provider to candidate.providerId)
                merged.chapterCount shouldBe rows.single { it.provider == merged.provider }.chapterCount
            }
            val details = rows.associateBy { it.provider to it.providerId }
            val recovered = recoverVerifiedCatalogIdentity(rows.map { it.withQuarantinedIdentity() }, details)
            recovered?.hasIdentityConflict shouldBe false
            recovered?.externalIds shouldBe mapOf("mal" to "9982", candidate.provider to candidate.providerId)
        }

        listOf(
            ani.copy(externalIds = emptyMap()),
            ani.copy(externalIds = mapOf("mal" to "different")),
            ani.copy(externalIds = mapOf("mal" to mal.providerId, "anilist" to "wrong")),
            ani.copy(volumeCount = 48),
            ani.copy(endDate = "2017-12-20"),
            ani.copy(startDate = "2006-05-13"),
            ani.copy(startDate = "2006-05-12", authors = emptyList(), artists = emptyList()),
            ani.copy(startDate = "2006-05-12", volumeCount = 48),
            ani.copy(startDate = null),
            ani.copy(authors = emptyList(), artists = emptyList()),
            ani.copy(artists = listOf("Different creator")),
            ani.copy(format = CatalogItemFormat.NOVEL),
            ani.copy(title = "Usogui sequel"),
        ).forEach { candidate ->
            listOf(listOf(mal, candidate), listOf(candidate, mal)).forEach { ordered ->
                mergeSearchCatalogItemsByVerifiedIdentity(ordered).size shouldBe 2
            }
        }
        val ongoing = mal.copy(
            title = "Fixture ongoing work",
            status = CatalogItemStatus.ONGOING,
            endDate = null,
            chapterCount = 400,
            volumeCount = null,
        )
        val other = ongoing.copy(
            provider = "anilist",
            providerId = "fixture-ongoing",
            externalIds = mapOf("mal" to ongoing.providerId),
            chapterCount = 800,
        )
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(ongoing, other)).single()
            .hasIdentityConflict shouldBe false
    }

    @Test
    fun `richer verified bibliographic record becomes the anchor without ranking chapter totals`() {
        val sparse = CatalogItem(
            provider = "mal",
            providerId = "fixture-coverage-mal",
            title = "Fixture work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator"),
            startDate = "2020-01-01",
            chapterCount = 800,
        )
        val rich = sparse.copy(
            provider = "anilist",
            providerId = "fixture-coverage-ani",
            externalIds = mapOf("mal" to sparse.providerId),
            chapterCount = 400,
            synopsis = "Verified synopsis",
            coverUrl = "https://example.test/cover.jpg",
            artists = listOf("Artist"),
            status = CatalogItemStatus.ONGOING,
        )
        listOf(listOf(sparse, rich), listOf(rich, sparse)).forEach { rows ->
            val merged = mergeSearchCatalogItemsByVerifiedIdentity(rows).single()
            merged.provider shouldBe rich.provider
            merged.providerId shouldBe rich.providerId
            merged.chapterCount shouldBe 400
            merged.synopsis shouldBe rich.synopsis
            merged.externalIds shouldBe mapOf("mal" to sparse.providerId, "anilist" to rich.providerId)
            merged.titleEvidence.map { it.provider to it.providerWorkId }.toSet() shouldBe
                setOf(sparse.provider to sparse.providerId, rich.provider to rich.providerId)
            merged.metadataEvidence.associate { it.provider to it.chapterCount } shouldBe
                mapOf(sparse.provider to 800, rich.provider to 400)
            merged.withQuarantinedIdentity().chapterCount shouldBe 400
            merged.hasIdentityConflict shouldBe false
        }
        val originalAnchor = mergeCatalogItemsByVerifiedIdentity(listOf(sparse, rich)).single()
        val later = rich.copy(chapterCount = 900, bannerUrl = "https://example.test/banner.jpg")
        val consolidated = mergeSearchCatalogItemsByVerifiedIdentity(listOf(originalAnchor, later)).single()
        consolidated.provider shouldBe originalAnchor.provider
        consolidated.providerId shouldBe originalAnchor.providerId
        consolidated.externalIds shouldBe originalAnchor.externalIds
    }

    @Test
    fun `quarantine never borrows a foreign catalog chapter count and exact detail preserves observations`() {
        val sparse = original.copy(
            provider = "mal",
            providerId = "fixture-extents",
            externalIds = emptyMap(),
            chapterCount = null,
            volumeCount = null,
        )
        val peer = sparse.copy(
            provider = "anilist",
            providerId = "fixture-extents-ani",
            externalIds = mapOf("mal" to sparse.providerId),
            chapterCount = 800,
            volumeCount = 40,
        )
        val merged = mergeCatalogItemsByVerifiedIdentity(listOf(sparse, peer)).single()
        merged.chapterCount shouldBe 800
        merged.volumeCount shouldBe 40
        merged.withQuarantinedIdentity().chapterCount shouldBe null
        merged.withQuarantinedIdentity().volumeCount shouldBe null
        val detail = sparse.copy(chapterCount = 400, volumeCount = 20)
        val enriched = reconcileNativeCatalogDetailIdentities(
            listOf(sparse),
            mapOf((sparse.provider to sparse.providerId) to detail),
        ).single()
        enriched.chapterCount shouldBe 400
        enriched.metadataEvidence.mapNotNull { it.chapterCount }.distinct() shouldBe listOf(400)
        val revised = detail.copy(chapterCount = 450)
        val observed = reconcileNativeCatalogDetailIdentities(
            listOf(enriched),
            mapOf((sparse.provider to sparse.providerId) to revised),
        ).single()
        observed.chapterCount shouldBe 400
        observed.metadataEvidence.mapNotNull { it.chapterCount }.toSet() shouldBe setOf(400, 450)
    }

    @Test
    fun `published creator aliases recover exact crosswalk without granting inferred identities`() {
        val mal = original.copy(
            provider = "mal",
            providerId = "141833",
            title = "The Summer Hikaru Died",
            authors = listOf("Mokumokuren"),
            artists = listOf("Mokumokuren"),
            country = "JP",
            startDate = "2021-08-31",
            endDate = "2026-10-20",
            status = CatalogItemStatus.COMPLETED,
            chapterCount = 51,
            volumeCount = 10,
            externalIds = emptyMap(),
        )
        val ani = mal.copy(
            provider = "anilist",
            providerId = "138603",
            authors = listOf("Mokmok Len"),
            artists = listOf("Mokmok Len"),
            chapterCount = 160,
            externalIds = mapOf("mal" to mal.providerId),
        )
        val rows = listOf(mal, ani)
        val quarantined = mergeSearchCatalogItemsByVerifiedIdentity(rows)
        quarantined.size shouldBe 2
        quarantined.any(CatalogItem::hasIdentityConflict) shouldBe true
        val details = rows.associateBy { it.provider to it.providerId }
        val key = ani.provider to ani.providerId
        val aliases = mapOf(
            key to CreatorCreditRole.entries.map { role ->
                SearchCreatorAliasGroup(role, setOf("Mokmok Len", "Mokumokuren"))
            },
        )
        recoverVerifiedCatalogIdentity(quarantined, details) shouldBe null
        val recovered = recoverVerifiedCatalogIdentity(quarantined, details, aliases)
        recovered?.externalIds shouldBe mapOf("mal" to "141833", "anilist" to "138603")
        recovered?.authors shouldBe mal.authors
        recovered?.artists shouldBe mal.artists
        recovered?.hasIdentityConflict shouldBe false
        val merged = mergeSearchCatalogItemsByVerifiedIdentity(rows, aliases).single()
        merged.externalIds shouldBe mapOf("mal" to "141833", "anilist" to "138603")
        merged.authors shouldBe mal.authors
        merged.artists shouldBe mal.artists
        merged.hasIdentityConflict shouldBe false

        val roleOnly = aliases.mapValues { (_, groups) -> groups.filter { it.role == CreatorCreditRole.AUTHOR } }
        mergeSearchCatalogItemsByVerifiedIdentity(rows, roleOnly).size shouldBe 2
        recoverVerifiedCatalogIdentity(quarantined, details, roleOnly) shouldBe null
        val otherWork = mapOf(("anilist" to "unrelated") to aliases.getValue(key))
        recoverVerifiedCatalogIdentity(quarantined, details, otherWork) shouldBe null
        recoverVerifiedCatalogIdentity(quarantined, details - key, aliases) shouldBe null
        for (rejected in listOf(
            ani.copy(externalIds = emptyMap()),
            ani.copy(externalIds = mapOf("mal" to "999")),
            ani.copy(country = "KR"),
            ani.copy(format = CatalogItemFormat.NOVEL),
            ani.copy(startDate = "2022-01-01"),
        )) {
            recoverVerifiedCatalogIdentity(quarantined, details + (key to rejected), aliases) shouldBe null
        }
    }

    @Test
    fun `exact AniList bridge resolves role-specific creator aliases across Kitsu and MAL`() {
        val mal = CatalogItem(
            provider = "mal",
            providerId = "166841",
            title = "The Red Sleeve",
            format = CatalogItemFormat.MANHWA,
            startDate = "2021-09-30",
            chapterCount = 172,
            authors = listOf("Mikang Kang"),
            artists = listOf("CreativeSUMM"),
            externalIds = mapOf("anilist" to "150059"),
        )
        val ani = mal.copy(
            provider = "anilist",
            providerId = "150059",
            authors = listOf("Dopamine", "Mi-Gang Kang"),
            artists = listOf("CreativeSUMM"),
            externalIds = mapOf("mal" to "166841"),
        )
        val kitsu = mal.copy(
            provider = "kitsu",
            providerId = "77206",
            authors = listOf("Dopamine", "Mi-Gang Kang"),
            externalIds = mapOf("mal" to "166841", "anilist" to "150059"),
        )
        val rows = listOf(mal, kitsu, ani)
        val aliases = mapOf(
            ani.provider to ani.providerId to listOf(
                SearchCreatorAliasGroup(
                    CreatorCreditRole.AUTHOR,
                    setOf("Mi-Gang Kang", "Mikang Kang"),
                ),
                SearchCreatorAliasGroup(CreatorCreditRole.ARTIST, setOf("CreativeSUMM")),
            ),
        )

        fun assertKitsuAniOnly(items: List<CatalogItem>) {
            items.size shouldBe 2
            val isolatedMal = items.single { it.provider == "mal" }
            isolatedMal.hasIdentityConflict shouldBe true
            isolatedMal.externalIds shouldBe mapOf("mal" to "166841")
            val independentAniListGroup = items.single { it.externalIds["kitsu"] == "77206" }
            independentAniListGroup.hasIdentityConflict shouldBe false
            independentAniListGroup.externalIds shouldBe mapOf(
                "kitsu" to "77206",
                "anilist" to "150059",
            )
        }
        fun assertMalAniOnly(items: List<CatalogItem>) {
            items.size shouldBe 2
            val isolatedKitsu = items.single { it.provider == "kitsu" }
            isolatedKitsu.hasIdentityConflict shouldBe true
            isolatedKitsu.externalIds shouldBe mapOf("kitsu" to "77206")
            val independentMalAniGroup = items.single { it.provider == "mal" }
            independentMalAniGroup.hasIdentityConflict shouldBe false
            independentMalAniGroup.externalIds shouldBe mapOf(
                "mal" to "166841",
                "anilist" to "150059",
            )
        }

        // The exact Kitsu -> AniList edge is independently corroborated.
        // Without verified aliases, only the conflicting MAL claim is quarantined;
        // the clean Kitsu/AniList pair must not inherit that disputed MAL identity.
        assertKitsuAniOnly(mergeSearchCatalogItemsByVerifiedIdentity(rows))
        val merged = mergeSearchCatalogItemsByVerifiedIdentity(rows, aliases).single()
        merged.hasIdentityConflict shouldBe false
        merged.externalIds shouldBe mapOf(
            "mal" to "166841",
            "kitsu" to "77206",
            "anilist" to "150059",
        )
        merged.authors shouldBe mal.authors
        merged.artists shouldBe mal.artists

        val adjacentRows = rows.map { item ->
            item.copy(startDate = if (item.provider == "mal") "2021-09-29" else "2021-09-30")
        }
        mergeSearchCatalogItemsByVerifiedIdentity(adjacentRows, aliases).single().hasIdentityConflict shouldBe false
        val twoDayConflict = adjacentRows.map { item ->
            item.copy(startDate = if (item.provider == "mal") "2021-09-28" else item.startDate)
        }
        assertKitsuAniOnly(mergeSearchCatalogItemsByVerifiedIdentity(twoDayConflict, aliases))
        val conflictingExtent = rows.map { item ->
            item.copy(chapterCount = if (item.provider == "kitsu") 171 else item.chapterCount)
        }
        val corroboratedExtent = mergeSearchCatalogItemsByVerifiedIdentity(conflictingExtent, aliases).single()
        corroboratedExtent.hasIdentityConflict shouldBe false
        corroboratedExtent.externalIds shouldBe merged.externalIds
        val conflictingVolumes = rows.map { item ->
            item.copy(volumeCount = if (item.provider == "kitsu") 9 else 10)
        }
        assertMalAniOnly(mergeSearchCatalogItemsByVerifiedIdentity(conflictingVolumes, aliases))

        val wrongRole = mapOf(
            ani.provider to ani.providerId to listOf(
                SearchCreatorAliasGroup(
                    CreatorCreditRole.ARTIST,
                    setOf("Mi-Gang Kang", "Mikang Kang"),
                ),
                SearchCreatorAliasGroup(CreatorCreditRole.AUTHOR, setOf("CreativeSUMM")),
            ),
        )
        assertKitsuAniOnly(mergeSearchCatalogItemsByVerifiedIdentity(rows, wrongRole))
        val wrongWork = mapOf(("anilist" to "unrelated") to aliases.getValue(ani.provider to ani.providerId))
        assertKitsuAniOnly(mergeSearchCatalogItemsByVerifiedIdentity(rows, wrongWork))
        val wrongCrosswalk = ani.copy(externalIds = mapOf("mal" to "999"))
        mergeSearchCatalogItemsByVerifiedIdentity(
            rows.map {
                if (it.provider == "anilist") wrongCrosswalk else it
            },
            aliases,
        ).size shouldBe 3
    }

    @Test
    fun `multi creator bridge cannot treat two different people as aliases`() {
        val mal = CatalogItem(
            provider = "mal",
            providerId = "101",
            title = "Fixture work",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Original Writer"),
            artists = listOf("Shared Artist"),
            externalIds = mapOf("anilist" to "202"),
        )
        val kitsu = mal.copy(
            provider = "kitsu",
            providerId = "303",
            authors = listOf("Adaptation Writer"),
            externalIds = mapOf("mal" to "101", "anilist" to "202"),
        )
        val bridge = mal.copy(
            provider = "anilist",
            providerId = "202",
            authors = listOf("Original Writer", "Adaptation Writer"),
            externalIds = mapOf("mal" to "101"),
        )
        val rows = listOf(mal, kitsu, bridge)
        creatorConflictInVerifiedIdentityGroup(mal, kitsu, rows, ::contradictsCreatorRoles) shouldBe true
        creatorConflictInVerifiedIdentityGroup(kitsu, mal, rows, ::contradictsCreatorRoles) shouldBe true
        mergeSearchCatalogItemsByVerifiedIdentity(rows).singleOrNull() shouldBe null

        // A conflicting native snapshot must not be silently removed by
        // selecting the first row with the same catalog ID.
        val alternative = bridge.copy(country = "KR", authors = listOf("Other Writer"))
        val sameIdConflict = rows + alternative
        creatorConflictInVerifiedIdentityGroup(mal, kitsu, sameIdConflict, ::contradictsCreatorRoles) shouldBe true

        // A published alias group for one actual person can still corroborate
        // both spellings; a shared illustrator cannot cover an author conflict.
        val onePerson = bridge.copy(authors = listOf("Original Writer"))
        val aliases = mapOf(
            ("anilist" to "202") to listOf(
                SearchCreatorAliasGroup(CreatorCreditRole.AUTHOR, setOf("Original Writer", "Adaptation Writer")),
            ),
        )
        val validRows = listOf(mal, kitsu, onePerson)
        for (first in validRows.indices) {
            val remaining = validRows.filterIndexed { index, _ -> index != first }
            for (tail in listOf(remaining, remaining.reversed())) {
                val merged = mergeSearchCatalogItemsByVerifiedIdentity(listOf(validRows[first]) + tail, aliases)
                    .single()
                merged.hasIdentityConflict shouldBe false
                merged.externalIds shouldBe mapOf("mal" to "101", "kitsu" to "303", "anilist" to "202")
            }
        }
        mergeSearchCatalogItemsByVerifiedIdentity(validRows + alternative, aliases).singleOrNull() shouldBe null
        val contradictoryKitsu = kitsu.copy(externalIds = kitsu.externalIds + ("mal" to "999"))
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(mal, contradictoryKitsu, onePerson), aliases)
            .singleOrNull() shouldBe null
    }

    @Test
    fun `discover normalizes repeated snapshots that differ only in rating`() {
        val first = original.copy(externalIds = emptyMap())
        val second = peer.copy(externalIds = emptyMap())
        val rated = first.copy(score = CatalogScore("kitsu", 8.0), scores = listOf(CatalogScore("kitsu", 8.0)))
        val result = deduplicateCatalogItemsAcrossSections(listOf(listOf(first), listOf(second), listOf(rated)))
        result.flatten().size shouldBe 1
        result.flatten().single().scores.single().value shouldBe 8.0
    }

    @Test
    fun `discover keeps known identity conflict before heuristic suppression`() {
        val result = deduplicateCatalogItemsAcrossSections(listOf(listOf(original), listOf(peer)))
        result.flatten().size shouldBe 2
        result.flatten().all { it.hasIdentityConflict } shouldBe true
        result.flatten().all { it.externalIds == mapOf(it.provider to it.providerId) } shouldBe true
    }

    @Test
    fun `clean verified association remains one card across all search stages`() {
        val clean = peer.copy(externalIds = mapOf("kitsu" to "fixture-k", "mal" to "101"))
        val base = mergeCatalogItemsByVerifiedIdentity(listOf(original, clean))
        base.size shouldBe 1
        base.single().externalIds["mal"] shouldBe "101"
        collapseCorroboratedSearchDuplicates(base).size shouldBe 1
        applySearchDuplicateEvidence(base, emptyMap(), collapse = true).size shouldBe 1
    }

    @Test
    fun `repeated identical native snapshots cannot veto independently corroborated discover pair`() {
        val first = original.copy(externalIds = emptyMap())
        val second = peer.copy(externalIds = emptyMap())
        listOf(first to second, second to first).forEach { (a, b) ->
            deduplicateCatalogItemsAcrossSections(listOf(listOf(a), listOf(b))).flatten().size shouldBe 1
            val replay = deduplicateCatalogItemsAcrossSections(listOf(listOf(a), listOf(b), listOf(a)))
            replay.map { it.map { item -> item.provider to item.providerId } } shouldBe
                listOf(listOf(a.provider to a.providerId), emptyList(), emptyList())
        }
    }

    @Test
    fun `discover retains verified evidence even when bibliographic suppression hides its source`() {
        val first = original.copy(
            score = CatalogScore("kitsu", 80.0, 100.0),
            scores = listOf(CatalogScore("kitsu", 80.0, 100.0)),
        )
        val second = peer.copy(
            externalIds = mapOf("kitsu" to "fixture-k", "mal" to "101"),
            score = CatalogScore("bangumi", 6.0),
            scores = listOf(CatalogScore("bangumi", 6.0)),
        )
        listOf(first to second, second to first).forEach { (a, b) ->
            collapseCorroboratedSearchDuplicates(listOf(a, b)).size shouldBe 1
            val card = deduplicateCatalogItemsAcrossSections(listOf(listOf(a), listOf(b))).flatten().single()
            (card.provider to card.providerId) shouldBe (a.provider to a.providerId)
            card.externalIds["kitsu"] shouldBe "fixture-k"
            card.externalIds["bangumi"] shouldBe "fixture-b"
            card.scores.map(CatalogScore::provider).toSet() shouldBe setOf("kitsu", "bangumi")
        }
    }

    @Test
    fun `discover does not acquire IDs or ratings through presentation-only suppression`() {
        val first = original.copy(externalIds = emptyMap())
        val second = peer.copy(
            externalIds = emptyMap(),
            score = CatalogScore("bangumi", 6.0),
            scores = listOf(CatalogScore("bangumi", 6.0)),
        )
        val card = deduplicateCatalogItemsAcrossSections(listOf(listOf(first), listOf(second))).flatten().single()
        card.externalIds shouldBe mapOf("kitsu" to "fixture-k")
        card.scores shouldBe emptyList()
    }

    @Test
    fun `discover retains genuinely distinct same provider works with otherwise similar evidence`() {
        val first = original.copy(externalIds = emptyMap())
        val distinct = first.copy(providerId = "fixture-distinct")
        val other = peer.copy(externalIds = emptyMap())
        val result = deduplicateCatalogItemsAcrossSections(listOf(listOf(first), listOf(other), listOf(distinct)))
        result.flatten().map { it.provider to it.providerId } shouldBe
            listOf(first, other, distinct).map { it.provider to it.providerId }
    }
}
