package tachiyomi.domain.tsuzuki.catalog.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence

class CatalogSearchResultPresentationTest {
    private val naruto = CatalogItem("mal", "1", "Naruto", format = CatalogItemFormat.MANGA)
    private val eight = CatalogItem("bangumi", "8", "NARUTO -ナルト- (08)", format = CatalogItemFormat.MANGA)
    private val nine = CatalogItem("bangumi", "9", "NARUTO -ナルト- (09)", format = CatalogItemFormat.MANGA)
    private val sequel = CatalogItem("mal", "2", "Naruto Gaiden", format = CatalogItemFormat.MANGA)

    @Test
    fun `same primary title extras aliases and different extents preserve separate editions`() {
        val original = CatalogItem(
            "mal",
            "87844",
            "The Fable",
            format = CatalogItemFormat.MANGA,
            chapterCount = 240,
        )
        val extras = original.copy(
            provider = "shikimori",
            providerId = "161696",
            titles = mapOf("alias" to "The Fable Omakes"),
            chapterCount = 16,
            externalIds = mapOf("mal" to original.providerId),
        )
        hasDistinctPrimaryEdition(original, extras) shouldBe true
        hasDistinctPrimaryEdition(original, extras.copy(chapterCount = 240)) shouldBe false
        val sideStory = original.copy(
            titles = mapOf("alias" to "The Fable Side Story"),
            chapterCount = 24,
            volumeCount = 2,
        )
        hasDistinctPrimaryEdition(original, sideStory) shouldBe true
        val rows = mergeSearchCatalogItemsByVerifiedIdentity(listOf(original, extras))
        rows.size shouldBe 2
        rows.first().hasIdentityConflict shouldBe false
        rows.last().hasIdentityConflict shouldBe true
    }

    @Test
    fun `late verified crosswalk consolidates different titles and preserves both native ratings`() {
        val mal = CatalogItem(
            provider = "mal",
            providerId = "m1",
            title = "English title",
            score = CatalogScore("mal", 8.0, 10.0),
        )
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Unrelated native spelling",
            externalIds = mapOf("mal" to "m1"),
            score = CatalogScore("kitsu", 90.0, 100.0),
        )
        val projection = projectEnrichedCatalogWithVerifiedIdentity(listOf(mal, kitsu)) { it }
        projection.items.single().scores.map { it.provider }.toSet() shouldBe setOf("mal", "kitsu")
        projection.groups.single().suppressedEvidenceRetained shouldBe setOf("kitsu" to "k1")
        projection.items.single().externalIds["kitsu"] shouldBe "k1"
    }

    @Test
    fun `exact native detail crosswalk consolidates otherwise separate bibliography identities`() {
        val kitsu = CatalogItem("kitsu", "54378", "My Wife Is a Demon Queen", format = CatalogItemFormat.MANHUA)
        val updates = CatalogItem("mangaupdates", "152873", kitsu.title, format = CatalogItemFormat.MANHUA)
        val items = listOf(kitsu, updates)
        val native = kitsu.copy(externalIds = mapOf("mangaupdates" to "152873", "anilist" to "107966"))
        val key = kitsu.provider to kitsu.providerId

        mergeSearchCatalogItemsByVerifiedIdentity(items).size shouldBe 2
        val verified = reconcileNativeCatalogDetailIdentities(items, mapOf(key to native))
        val merged = mergeSearchCatalogItemsByVerifiedIdentity(verified).single()
        merged.externalIds shouldBe mapOf("kitsu" to "54378", "mangaupdates" to "152873", "anilist" to "107966")

        reconcileNativeCatalogDetailIdentities(items, mapOf(key to native.copy(providerId = "other"))) shouldBe items
        reconcileNativeCatalogDetailIdentities(items, mapOf(key to native.copy(title = "Another title"))) shouldBe items
        val conflicting = reconcileNativeCatalogDetailIdentities(
            listOf(kitsu.copy(externalIds = mapOf("anilist" to "999")), updates),
            mapOf(key to native),
        )
        conflicting.first().hasIdentityConflict shouldBe true
        conflicting.first().externalIds shouldBe mapOf("kitsu" to "54378")
        mergeSearchCatalogItemsByVerifiedIdentity(conflicting).size shouldBe 2

        val wrongFormat = reconcileNativeCatalogDetailIdentities(
            items,
            mapOf(key to native.copy(format = CatalogItemFormat.NOVEL)),
        )
        wrongFormat.first().hasIdentityConflict shouldBe true
        mergeSearchCatalogItemsByVerifiedIdentity(wrongFormat).size shouldBe 2
    }

    @Test
    fun `known origin contradictions prevent native recovery and visual suppression`() {
        val first = CatalogItem(
            "mal",
            "m1",
            "Work",
            format = CatalogItemFormat.MANGA,
            country = "JP",
            authors = listOf("Creator"),
            startDate = "2020",
        )
        val peer = first.copy(provider = "anilist", providerId = "a1", country = "KR")
        val rows = listOf(first, peer)

        collapseCorroboratedSearchDuplicates(rows).size shouldBe 2
        collapseFastCatalogPresentation(rows).size shouldBe 2
        mergeVerifiedNativeRatingMetadata(first, first.copy(country = "KR")) shouldBe null
        mergeVerifiedNativeBibliographyMetadata(first, first.copy(country = "KR")) shouldBe null
        reconcileNativeCatalogDetailIdentities(
            listOf(first),
            mapOf(("mal" to "m1") to first.copy(country = "KR")),
        ).single().hasIdentityConflict shouldBe true

        mergeVerifiedNativeRatingMetadata(first, first.copy(country = "Japan"))?.country shouldBe "JP"
        mergeVerifiedNativeRatingMetadata(first.copy(country = null), first)?.country shouldBe "JP"
        mergeVerifiedNativeBibliographyMetadata(first.copy(country = null), first)?.country shouldBe "JP"
        collapseCorroboratedSearchDuplicates(listOf(first, peer.copy(country = "Japan"))).size shouldBe 1
        collapseCorroboratedSearchDuplicates(listOf(first, peer.copy(country = null))).size shouldBe 1
    }

    @Test
    fun `origin conflict cannot be hidden by shared IDs or an originless bridge`() {
        val first = CatalogItem("mal", "m1", "Work", country = "JP")
        val bridge = CatalogItem(
            "kitsu",
            "k1",
            "Work",
            externalIds = mapOf("mal" to "m1", "anilist" to "a1"),
        )
        val peer = CatalogItem("anilist", "a1", "Work", country = "KR")
        val rows = listOf(first, bridge, peer)

        mergeSearchCatalogItemsByVerifiedIdentity(rows).size shouldBe 3
        val merged = mergeCatalogItemsByVerifiedIdentity(rows)
        merged.size shouldBe 3
        merged.all { it.hasIdentityConflict } shouldBe true
        val sections = deduplicateCatalogItemsAcrossSections(rows.map { listOf(it) })
        sections.flatten().map { it.provider to it.providerId }.toSet() shouldBe
            rows.map { it.provider to it.providerId }.toSet()

        mergeCatalogItemsByVerifiedIdentity(listOf(first, bridge, peer.copy(country = "Japan")))
            .size shouldBe 1
    }

    @Test
    fun `retained origin evidence blocks a conflicting identity even without a displayed origin`() {
        val item = CatalogItem(
            "mal",
            "m1",
            "Work",
            externalIds = mapOf("anilist" to "a1"),
            metadataEvidence = listOf(
                CatalogMetadataEvidence("mal", "m1", CatalogItemFormat.UNKNOWN, "JP"),
                CatalogMetadataEvidence("anilist", "a1", CatalogItemFormat.UNKNOWN, "KR"),
            ),
        )

        item.safeExternalIdsOrNull() shouldBe null
        mergeCatalogItemsByVerifiedIdentity(listOf(item)).single().hasIdentityConflict shouldBe true
        mergeVerifiedNativeRatingMetadata(item.copy(metadataEvidence = emptyList()), item) shouldBe null
    }

    @Test
    fun `native detail compact title differences do not discard published mappings`() {
        val base = CatalogItem("kitsu", "k1", "Demon Queen", format = CatalogItemFormat.MANHUA)
        val peer = base.copy(provider = "mal", providerId = "m1")
        val detail = base.copy(
            title = "DemonQueen",
            externalIds = mapOf("mal" to "m1"),
            authors = listOf("Creator"),
        )
        val key = base.provider to base.providerId
        val rows = listOf(base, peer)

        mergeVerifiedNativeRatingMetadata(base, detail)?.authors shouldBe listOf("Creator")
        val reconciled = reconcileNativeCatalogDetailIdentities(rows, mapOf(key to detail))
        mergeSearchCatalogItemsByVerifiedIdentity(reconciled).single().externalIds shouldBe
            mapOf("kitsu" to "k1", "mal" to "m1")

        listOf(
            detail.copy(providerId = "other"),
            detail.copy(title = "Different Work"),
            detail.copy(title = "Demon Queen 2"),
            detail.copy(format = CatalogItemFormat.NOVEL),
        ).forEach { invalid ->
            mergeVerifiedNativeRatingMetadata(base, invalid) shouldBe null
            val rejected = reconcileNativeCatalogDetailIdentities(rows, mapOf(key to invalid))
            mergeSearchCatalogItemsByVerifiedIdentity(rejected).size shouldBe 2
        }
    }

    @Test
    fun `transitive crosswalk cannot bridge conflicting creator roles through sparse metadata`() {
        val first =
            CatalogItem("mal", "m1", "Same Work", format = CatalogItemFormat.MANGA, authors = listOf("Author A"))
        val bridge = first.copy(
            provider = "kitsu",
            providerId = "k1",
            authors = emptyList(),
            externalIds = mapOf("mal" to "m1", "mangaupdates" to "u1"),
        )
        val last = first.copy(provider = "mangaupdates", providerId = "u1", authors = listOf("Author B"))
        val rows = listOf(first, bridge, last)

        val rejected = mergeSearchCatalogItemsByVerifiedIdentity(rows)
        rejected.size shouldBe 3
        rejected.all { it.hasIdentityConflict } shouldBe true
        rejected.all { it.externalIds == mapOf(it.provider to it.providerId) } shouldBe true

        val compatible = last.copy(authors = first.authors)
        mergeSearchCatalogItemsByVerifiedIdentity(listOf(first, bridge, compatible)).size shouldBe 1
    }

    @Test
    fun `known publication months cannot be contradicted by partial or full dates`() {
        val first = CatalogItem("mal", "m1", "Same Work", format = CatalogItemFormat.MANGA, startDate = "2020-01")
        val peer = first.copy(provider = "kitsu", providerId = "k1", externalIds = mapOf("mal" to "m1"))

        listOf("2020-02", "2020-02-01").forEach { date ->
            val other = peer.copy(startDate = date)
            conflictsSearchPublicationDate(first, other) shouldBe true
            mergeSearchCatalogItemsByVerifiedIdentity(listOf(first, other)).size shouldBe 2
        }
        listOf("2020", "2020-01-10").forEach { date ->
            val other = peer.copy(startDate = date)
            conflictsSearchPublicationDate(first, other) shouldBe false
            mergeSearchCatalogItemsByVerifiedIdentity(listOf(first, other)).size shouldBe 1
        }
    }

    @Test
    fun `native details fill missing positive extents and refine compatible date precision`() {
        val base = CatalogItem(
            "kitsu",
            "k1",
            "Example",
            format = CatalogItemFormat.MANGA,
            startDate = "2020-01",
            chapterCount = 0,
            volumeCount = 0,
        )
        val detail = base.copy(startDate = "2020-01-10", chapterCount = 30, volumeCount = 4)
        val key = base.provider to base.providerId
        val peer = base.copy(provider = "mal", providerId = "m1")
        val rows = listOf(base, peer)

        val enriched = reconcileNativeCatalogDetailIdentities(rows, mapOf(key to detail)).first()
        enriched.startDate shouldBe "2020-01-10"
        enriched.chapterCount shouldBe 30
        enriched.volumeCount shouldBe 4
        mergeVerifiedNativeRatingMetadata(base, detail)?.startDate shouldBe "2020-01-10"
        mergeVerifiedNativeRatingMetadata(detail, base)?.startDate shouldBe "2020-01-10"
        mergeVerifiedNativeRatingMetadata(base, detail.copy(startDate = ""))?.startDate shouldBe "2020-01"
        mergeVerifiedNativeRatingMetadata(base, detail.copy(startDate = "2020-02-10")) shouldBe null

        val projected = applySearchDuplicateEvidence(rows, mapOf(key to detail), collapse = false).first()
        projected.startDate shouldBe "2020-01-10"
        projected.chapterCount shouldBe 30
        projected.volumeCount shouldBe 4
    }

    @Test
    fun `exact identity fills zero extent only from unambiguous positive evidence`() {
        val first = CatalogItem(
            "mal",
            "m1",
            "Example",
            format = CatalogItemFormat.MANGA,
            chapterCount = 0,
            volumeCount = 0,
        )
        val peer = first.copy(
            provider = "kitsu",
            providerId = "k1",
            externalIds = mapOf("mal" to "m1"),
            chapterCount = 30,
            volumeCount = 4,
        )
        val merged = mergeSearchCatalogItemsByVerifiedIdentity(listOf(first, peer)).single()
        merged.chapterCount shouldBe 30
        merged.volumeCount shouldBe 4

        val conflictingExtent = peer.copy(provider = "hikka", providerId = "h1", chapterCount = 60)
        val ambiguous = mergeSearchCatalogItemsByVerifiedIdentity(listOf(first, peer, conflictingExtent)).single()
        ambiguous.chapterCount shouldBe 0
        ambiguous.volumeCount shouldBe 4
    }

    @Test
    fun `native detail aliases and credits replace blank placeholders without copying mappings in presentation`() {
        val original = CatalogItem(
            "mal",
            "m1",
            "Example Work",
            format = CatalogItemFormat.MANGA,
            startDate = "2020",
            authors = listOf("Creator"),
        )
        val sparse = original.copy(
            provider = "kitsu",
            providerId = "k1",
            authors = listOf(" "),
            artists = listOf(""),
            titles = mapOf("en" to ""),
        )
        val detail = sparse.copy(
            authors = listOf("Creator"),
            artists = listOf("Artist"),
            titles = mapOf("en" to "Example Work", "ja" to "Native title"),
            externalIds = mapOf("mal" to "m1"),
        )
        val key = sparse.provider to sparse.providerId
        val rows = listOf(original, sparse)
        val result = applySearchDuplicateEvidence(rows, mapOf(key to detail), collapse = false).last()
        result.authors shouldBe listOf("Creator")
        result.artists shouldBe listOf("Artist")
        result.titles shouldBe detail.titles
        result.externalIds shouldBe emptyMap()
        mergeVerifiedNativeRatingMetadata(sparse, detail)?.authors shouldBe listOf("Creator")
        reconcileNativeCatalogDetailIdentities(rows, mapOf(key to detail)).last().externalIds shouldBe
            mapOf("mal" to "m1")
    }

    @Test
    fun `exact identities fill blank credits while preserving verified native names`() {
        val first = CatalogItem("mal", "m1", "Example Work", authors = listOf(" "), artists = listOf(""))
        val peer = first.copy(
            provider = "kitsu",
            providerId = "k1",
            authors = listOf("Author"),
            artists = listOf("Artist"),
            externalIds = mapOf("mal" to "m1"),
        )
        val merged = mergeSearchCatalogItemsByVerifiedIdentity(listOf(first, peer)).single()
        merged.authors shouldBe listOf("Author")
        merged.artists shouldBe listOf("Artist")
        val withNative = first.copy(authors = listOf("Author", " "), artists = listOf("Artist"))
        val preserved = mergeSearchCatalogItemsByVerifiedIdentity(listOf(withNative, peer)).single()
        preserved.authors shouldBe listOf("Author")
        preserved.artists shouldBe listOf("Artist")
    }

    @Test
    fun `verified search rejects a dated spinoff crosswalk without losing the clean pair`() {
        val original = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            startDate = "1997-07-22",
            externalIds = mapOf("mal" to "21"),
            score = CatalogScore("kitsu", 80.0, 100.0),
        )
        val peer = original.copy(
            provider = "mal",
            providerId = "21",
            externalIds = emptyMap(),
            score = CatalogScore("mal", 8.0),
            scores = listOf(CatalogScore("mal", 8.0)),
        )
        val spinoff = original.copy(
            provider = "bangumi",
            providerId = "episode-a",
            title = "One Piece: Episode A",
            startDate = "2020-01-01",
            score = CatalogScore("bangumi", 6.0),
            scores = listOf(CatalogScore("bangumi", 6.0)),
        )
        val projection = projectEnrichedCatalogWithVerifiedIdentity(listOf(original, peer, spinoff)) { it }
        projection.items.map { it.providerId } shouldBe listOf("38", "episode-a")
        projection.items.first().scores.map { it.provider }.toSet() shouldBe setOf("kitsu", "mal")
        projection.items.first().externalIds["bangumi"] shouldBe null
        projection.items.last().externalIds shouldBe mapOf("bangumi" to "episode-a")
        projection.items.last().hasIdentityConflict shouldBe true
        projection.groups.single().suppressedEvidenceRetained shouldBe setOf("mal" to "21")
    }

    @Test
    fun `third party crosswalk cannot merge incompatible publication dates or import scores`() {
        val first = naruto.copy(startDate = "1999-01-01", externalIds = mapOf("kitsu" to "38"))
        val second = first.copy(provider = "bangumi", providerId = "other", startDate = "2001-01-01")
        val result = projectEnrichedCatalogWithVerifiedIdentity(listOf(first, second)) { it }
        result.items.map { it.providerId } shouldBe listOf("1", "other")
        result.items.all {
            it.hasIdentityConflict && it.externalIds == mapOf(it.provider to it.providerId)
        } shouldBe true
        result.groups shouldBe emptyList()
    }

    @Test
    fun `verified native detail mapping corroborates sparse records without copying IDs`() {
        val mal = CatalogItem("mal", "107931", "Blue Period", format = CatalogItemFormat.MANGA)
        val shikimori = mal.copy(provider = "shikimori")
        val items = listOf(mal, shikimori)
        val key = shikimori.provider to shikimori.providerId
        val mapped = shikimori.copy(externalIds = mapOf("mal" to mal.providerId))

        applySearchDuplicateEvidenceWithGroups(items, emptyMap(), collapse = true).items shouldBe items
        val projection = applySearchDuplicateEvidenceWithGroups(items, mapOf(key to mapped), collapse = true)
        projection.items shouldBe listOf(mal)
        val attestedShikimori = shikimori.copy(
            metadataEvidence = listOf(CatalogMetadataEvidence("shikimori", "107931", CatalogItemFormat.MANGA, null)),
        )
        projection.groups.single().suppressed shouldBe listOf(attestedShikimori)
        projection.groups.single().suppressedEvidenceRetained shouldBe emptySet()

        val wrong = mapped.copy(externalIds = mapOf("mal" to "999"))
        applySearchDuplicateEvidenceWithGroups(items, mapOf(key to wrong), collapse = true).items shouldBe items
        val foreign = mapped.copy(providerId = "other")
        applySearchDuplicateEvidenceWithGroups(items, mapOf(key to foreign), collapse = true).items shouldBe items
    }

    @Test
    fun `shared title and published mapping cannot hide an explicitly separate extras edition`() {
        val original = CatalogItem(
            "mal",
            "1",
            "The Fable",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Creator"),
            startDate = "2014",
            chapterCount = 240,
        )
        val extras = original.copy(
            provider = "shikimori",
            providerId = "2",
            title = "The Fable Extras",
            titles = mapOf("en" to original.title),
            externalIds = mapOf("mal" to original.providerId),
            chapterCount = 16,
        )
        val rows = listOf(original, extras)

        applySearchDuplicateEvidenceWithGroups(rows, emptyMap(), collapse = true).items shouldBe rows
    }

    @Test
    fun `verified search quarantines a crosswalk to an explicitly distinct edition even without dates`() {
        val original = CatalogItem(
            "mal",
            "1",
            "The Fable",
            format = CatalogItemFormat.MANGA,
            chapterCount = 240,
        )
        val extras = original.copy(
            provider = "shikimori",
            providerId = "2",
            title = "The Fable Extras",
            titles = mapOf("alias" to original.title),
            externalIds = mapOf("mal" to original.providerId),
            chapterCount = 16,
        )
        val result = mergeSearchCatalogItemsByVerifiedIdentity(listOf(original, extras))
        result.size shouldBe 2
        result.first().providerId shouldBe original.providerId
        result.first().hasIdentityConflict shouldBe false
        result.first().chapterCount shouldBe 240
        result.last().hasIdentityConflict shouldBe true
        result.last().externalIds shouldBe mapOf("shikimori" to "2")

        val indirect = listOf(
            original.copy(externalIds = mapOf("kitsu" to "third")),
            extras.copy(externalIds = mapOf("kitsu" to "third")),
        )
        val indirectResult = mergeSearchCatalogItemsByVerifiedIdentity(indirect)
        indirectResult.size shouldBe 2
        indirectResult.all { it.hasIdentityConflict } shouldBe true
    }

    @Test
    fun `a same ID detail naming a distinct edition cannot certify a new mapping`() {
        val original = CatalogItem("shikimori", "2", "The Fable", format = CatalogItemFormat.MANGA)
        val mal = original.copy(provider = "mal", providerId = "1")
        val wrongDetail = original.copy(
            title = "The Fable Extras",
            titles = mapOf("alias" to original.title),
            externalIds = mapOf("mal" to "1"),
        )
        val rows = listOf(original, mal)
        val details = mapOf((original.provider to original.providerId) to wrongDetail)
        val reconciled = reconcileNativeCatalogDetailIdentities(rows, details)
        reconciled.first().hasIdentityConflict shouldBe true
        reconciled.first().externalIds shouldBe mapOf("shikimori" to "2")
        applySearchDuplicateEvidenceWithGroups(rows, details, collapse = true).items shouldBe rows
    }

    @Test
    fun `exact work takes priority without losing identities`() {
        prioritizeCatalogSearchResults("naruto", listOf(eight, sequel, naruto, nine)) shouldBe
            listOf(naruto, eight, sequel, nine)
    }

    @Test
    fun `partial Boku no Hero title precedes unrelated results and alias-only prefix`() {
        val main = CatalogItem("mal", "hero", "Boku no Hero Academia", format = CatalogItemFormat.MANGA)
        val spinOff = main.copy(providerId = "smash", title = "Boku no Hero Academia Smash!!")
        val unrelated = main.copy(providerId = "other", title = "Oumagadoki Doubutsuen")
        val aliasOnly = unrelated.copy(providerId = "alias", titles = mapOf("alt" to "Boku no Hero companion"))
        val rows = listOf(unrelated, aliasOnly, main, spinOff)
        prioritizeCatalogSearchResults("Boku no hero", rows) shouldBe listOf(main, spinOff, aliasOnly, unrelated)
        secondaryUnrelatedSearchResults("Boku no hero", rows) shouldBe listOf(unrelated)
    }

    @Test
    fun primary_title_prefix_outranks_an_exact_alias_from_another_work() {
        val main = CatalogItem("mal", "hero", "Boku no Hero Academia", format = CatalogItemFormat.MANGA)
        val aliasOnly = CatalogItem(
            "kitsu",
            "wrong-work",
            "Oumagadoki Doubutsuen",
            format = CatalogItemFormat.MANGA,
            titles = mapOf("alt" to "Boku no Hero"),
        )

        prioritizeCatalogSearchResults("Boku no Hero", listOf(aliasOnly, main)) shouldBe
            listOf(main, aliasOnly)
    }

    @Test
    fun `shared Japanese alias must not suppress the distinct Hero volume zero`() {
        val main = CatalogItem(
            "kitsu",
            "26004",
            "Boku no Hero Academia",
            format = CatalogItemFormat.MANGA,
            startDate = "2014-07-07",
            volumeCount = 42,
            titles = mapOf("ja" to "僕のヒーローアカデミア"),
        )
        val zero = main.copy(
            providerId = "41032",
            title = "Boku no Hero Academia Volume Zero",
            startDate = "2018-08-03",
            volumeCount = 1,
        )
        val rows = listOf(zero, main)
        collapseCorroboratedSearchDuplicates(rows) shouldBe rows
        prioritizeCatalogSearchResults("Boku no Hero Academia", rows) shouldBe listOf(main, zero)
    }

    @Test
    fun `repeated numbered Bangumi candidates move to secondary presentation only`() {
        secondaryNumberedSearchResults("Naruto", listOf(eight, sequel, naruto, nine)) shouldBe listOf(eight, nine)
        secondaryNumberedSearchResults("Naruto 08", listOf(eight, naruto, nine)) shouldBe emptyList()
        secondaryNumberedSearchResults("Naruto", listOf(eight, nine)) shouldBe emptyList()
        secondaryNumberedSearchResults("Naruto", listOf(eight, naruto)) shouldBe emptyList()
        secondaryNumberedSearchResults("Naruto", listOf(eight.copy(provider = "kitsu"), naruto, nine)) shouldBe
            emptyList()
    }

    @Test
    fun `corroborated Naruto rows collapse only in search presentation and preserve sequel`() {
        val original = naruto.copy(startDate = "1999-09-21", authors = listOf("Masashi Kishimoto"))
        val duplicateA = original.copy(provider = "kitsu", providerId = "fixture-a", title = "NARUTO")
        val duplicateB = original.copy(provider = "bangumi", providerId = "fixture-b")
        val related = sequel.copy(startDate = "2015-04-27", authors = original.authors)

        val results = collapseCorroboratedSearchDuplicates(listOf(original, duplicateA, duplicateB, related))

        results shouldBe listOf(original, related)
        results.first().externalIds shouldBe emptyMap()
    }

    @Test
    fun `identical title and year are insufficient and contradictions remain visible`() {
        val original = naruto.copy(startDate = "1999")
        val other = original.copy(provider = "kitsu", providerId = "fixture-a")
        collapseCorroboratedSearchDuplicates(listOf(original, other)) shouldBe listOf(original, other)

        val known = original.copy(authors = listOf("Creator A"))
        val conflicting = other.copy(authors = listOf("Creator B"))
        collapseCorroboratedSearchDuplicates(listOf(known, conflicting)) shouldBe listOf(known, conflicting)

        val conflictingIdentity = known.copy(
            provider = "kitsu",
            providerId = "fixture-b",
            externalIds = mapOf("mal" to "different-work"),
        )
        collapseCorroboratedSearchDuplicates(listOf(known, conflictingIdentity)) shouldBe
            listOf(known, conflictingIdentity)
        val sameProvider = known.copy(providerId = "different-work")
        collapseCorroboratedSearchDuplicates(listOf(known, sameProvider)) shouldBe listOf(known, sameProvider)

        val differentFormat = other.copy(format = CatalogItemFormat.NOVEL, authors = known.authors)
        collapseCorroboratedSearchDuplicates(listOf(known, differentFormat)) shouldBe listOf(known, differentFormat)
        val differentYear = other.copy(startDate = "2000", authors = known.authors)
        collapseCorroboratedSearchDuplicates(listOf(known, differentYear)) shouldBe listOf(known, differentYear)
    }

    @Test
    fun `real Naruto creator order variants collapse after native details supply missing credits`() {
        val kitsu = naruto.copy(
            provider = "kitsu",
            providerId = "35",
            startDate = "1999-09-21",
            authors = listOf("Masashi Kishimoto"),
        )
        val mangaUpdates = kitsu.copy(
            provider = "mangaupdates",
            providerId = "17360452316",
            startDate = "1999",
            authors = listOf("Kishimoto Masashi"),
        )
        val shikimori = kitsu.copy(
            provider = "shikimori",
            providerId = "11",
            authors = listOf("Kishimoto, Masashi"),
        )
        collapseCorroboratedSearchDuplicates(listOf(kitsu, mangaUpdates, shikimori)) shouldBe listOf(kitsu)
        val missing = mangaUpdates.copy(authors = emptyList())
        collapseCorroboratedSearchDuplicates(listOf(kitsu, missing, shikimori)) shouldBe
            listOf(kitsu, missing, shikimori)
    }

    @Test
    fun `observed live Naruto rows consolidate around independent complementary evidence`() {
        val kitsu = naruto.copy(
            provider = "kitsu",
            providerId = "35",
            startDate = "1999-09-21",
            chapterCount = 700,
            volumeCount = 72,
            externalIds = mapOf("mal" to "11"),
        )
        val mangaUpdates = naruto.copy(
            provider = "mangaupdates",
            providerId = "17360452316",
            startDate = "1999",
        )
        val shikimori = naruto.copy(
            provider = "shikimori",
            providerId = "11",
            startDate = "1999-09-21",
            chapterCount = 700,
            authors = listOf("Masashi Kishimoto"),
            artists = listOf("Masashi Kishimoto"),
        )
        val native = mangaUpdates.copy(authors = listOf("Kishimoto Masashi", "KISHIMOTO Masashi"))
        val details = mapOf((mangaUpdates.provider to mangaUpdates.providerId) to native)
        val rows = listOf(kitsu, mangaUpdates, shikimori)
        collapseCorroboratedSearchDuplicates(rows) shouldBe rows
        rows.indices.forEach { first ->
            val rotated = rows.drop(first) + rows.take(first)
            val projected = applySearchDuplicateEvidence(rotated, details, collapse = true)
            projected.size shouldBe 1
            projected.single().providerId shouldBe rotated.first().providerId
            projected.single().externalIds shouldBe rotated.first().externalIds
        }
        val contradictory = mangaUpdates.copy(externalIds = mapOf("mal" to "999"))
        val badRows = listOf(kitsu, contradictory, shikimori)
        applySearchDuplicateEvidence(badRows, details, collapse = true).size shouldBe 3

        val incompleteAnchor = shikimori.copy(chapterCount = null)
        val incompleteRows = listOf(kitsu, mangaUpdates, incompleteAnchor)
        applySearchDuplicateEvidence(incompleteRows, details, collapse = true).size shouldBe 3

        val wrongCreator = native.copy(authors = listOf("Other Creator"))
        applySearchDuplicateEvidence(
            rows,
            mapOf((mangaUpdates.provider to mangaUpdates.providerId) to wrongCreator),
            collapse = true,
        ).size shouldBe 3
    }

    @Test
    fun `quarantined native detail cannot supply duplicate corroboration`() {
        val kitsu = naruto.copy(
            provider = "kitsu",
            providerId = "35",
            startDate = "1999-09-21",
            authors = listOf("Masashi Kishimoto"),
        )
        val updates = naruto.copy(
            provider = "mangaupdates",
            providerId = "17360452316",
            startDate = "1999",
            authors = emptyList(),
        )
        val native = updates.copy(authors = listOf("Kishimoto Masashi"))
        val rows = listOf(kitsu, updates)
        val key = updates.provider to updates.providerId
        applySearchDuplicateEvidence(rows, mapOf(key to native), collapse = true).size shouldBe 1
        applySearchDuplicateEvidence(
            rows,
            mapOf(key to native.copy(hasIdentityConflict = true)),
            collapse = true,
        ) shouldBe rows
    }

    @Test
    fun `native detail backed search suppression exposes its representative and hidden rows`() {
        val kitsu = naruto.copy(
            provider = "kitsu",
            providerId = "35",
            startDate = "1999-09-21",
            authors = listOf("Masashi Kishimoto"),
        )
        val updates = naruto.copy(
            provider = "mangaupdates",
            providerId = "17360452316",
            startDate = "1999",
            authors = emptyList(),
        )
        val shikimori = naruto.copy(
            provider = "shikimori",
            providerId = "11",
            startDate = "1999-09-21",
            authors = listOf("Kishimoto, Masashi"),
        )
        val native = updates.copy(authors = listOf("Kishimoto Masashi"))
        val rows = listOf(kitsu, updates, shikimori)
        val details = mapOf((updates.provider to updates.providerId) to native)

        val projection = applySearchDuplicateEvidenceWithGroups(rows, details, collapse = true)

        projection.items shouldBe applySearchDuplicateEvidence(rows, details, collapse = true)
        projection.items.map { it.providerId } shouldBe listOf("35")
        projection.groups.single().representative.providerId shouldBe "35"
        projection.groups.single().suppressed.map { it.providerId } shouldBe listOf("17360452316", "11")
    }

    @Test
    fun `cross section projection links corroborated suppression and preserves exact verified ratings`() {
        val kitsu = naruto.copy(
            provider = "kitsu",
            providerId = "35",
            startDate = "1999-09-21",
            authors = listOf("Masashi Kishimoto"),
            externalIds = mapOf("mal" to "11"),
            score = CatalogScore("kitsu", 80.0, 100.0),
        )
        val mal = naruto.copy(
            providerId = "11",
            startDate = "1999-09-21",
            authors = listOf("Masashi Kishimoto"),
            score = CatalogScore("mal", 8.5, 10.0),
        )
        val bangumi = naruto.copy(
            provider = "bangumi",
            providerId = "b1",
            startDate = "1999-09-21",
            authors = listOf("Masashi Kishimoto"),
            score = CatalogScore("bangumi", 8.9, 10.0),
        )

        val projection = deduplicateCatalogItemsAcrossSectionsWithGroups(
            listOf(listOf(kitsu), listOf(mal, bangumi)),
        )

        projection.sections.flatten().single().scores.map { it.provider }.toSet() shouldBe setOf("kitsu", "mal")
        projection.groups.single().representative.providerId shouldBe "35"
        projection.groups.single().suppressed.map { it.providerId } shouldBe listOf("11", "b1")
        projection.groups.single().suppressedEvidenceRetained shouldBe setOf("mal" to "11")
    }

    @Test
    fun `unrelated titles are separated while genuine aliases and partial queries stay accessible`() {
        val gaiden = sequel.copy(title = "Gaiden", titles = mapOf("en" to "Naruto Gaiden"))
        val unrelated = naruto.copy(providerId = "different", title = "A Selfish Man")
        val related = sequel.copy(title = "Boruto: Naruto Next Generations")
        val rows = listOf(unrelated, related, gaiden, naruto)
        prioritizeCatalogSearchResults("Naruto", rows) shouldBe listOf(naruto, gaiden, related, unrelated)
        secondaryUnrelatedSearchResults("Naruto", rows) shouldBe listOf(unrelated)
        secondaryUnrelatedSearchResults("Naru", rows) shouldBe listOf(unrelated)
    }

    @Test
    fun `multiple works consolidate without Shikimori while unrelated rows stay secondary`() {
        val primary = naruto.copy(
            provider = "kitsu",
            providerId = "35",
            startDate = "1999",
            externalIds = mapOf("mal" to "11"),
        )
        val mal = naruto.copy(
            providerId = "11",
            startDate = "1999-09-21",
            authors = listOf("Masashi Kishimoto"),
        )
        val updates = primary.copy(
            provider = "mangaupdates",
            providerId = "main",
            externalIds = emptyMap(),
            title = "ナルト",
            titles = mapOf("en" to "Naruto"),
            authors = listOf("Kishimoto Masashi"),
        )
        val related = sequel.copy(startDate = "2015", authors = mal.authors)
        val relatedPeer = related.copy(
            provider = "bangumi",
            providerId = "gaiden",
            title = "Gaiden",
            titles = mapOf("en" to "Naruto Gaiden"),
        )
        val novel = related.copy(providerId = "novel", format = CatalogItemFormat.NOVEL)
        val unrelated = naruto.copy(providerId = "other", title = "Unrelated Work")
        val merged = mergeCatalogItemsByVerifiedIdentity(
            listOf(primary, mal, updates, related, relatedPeer, novel, unrelated),
        )
        val results = collapseCorroboratedSearchDuplicates(merged)
        results.map { it.providerId } shouldBe listOf("35", related.providerId, "novel", "other")
        results.first().externalIds["mal"] shouldBe "11"
        results.first().externalIds["mangaupdates"] shouldBe null
        secondaryUnrelatedSearchResults("Naruto", results) shouldBe listOf(results.last())
    }

    @Test
    fun `conflicting publication date does not veto a separately corroborated pair`() {
        val kitsu = naruto.copy(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
        )
        val updates = kitsu.copy(
            provider = "mangaupdates",
            providerId = "55099564912",
            startDate = "1997",
            authors = listOf("ODA Eiichiro"),
        )
        val conflicting = kitsu.copy(
            provider = "bangumi",
            providerId = "3510",
            startDate = "1997-12-24",
            authors = emptyList(),
        )
        collapseCorroboratedSearchDuplicates(listOf(kitsu, updates, conflicting)) shouldBe
            listOf(kitsu, conflicting)
        val sparse = updates.copy(authors = emptyList())
        applySearchDuplicateEvidence(
            listOf(kitsu, sparse, conflicting),
            mapOf((updates.provider to updates.providerId) to updates),
            collapse = true,
        ) shouldBe listOf(kitsu, conflicting)

        val competing = conflicting.copy(authors = kitsu.authors)
        collapseCorroboratedSearchDuplicates(listOf(kitsu, updates, competing)) shouldBe
            listOf(kitsu, updates, competing)
        val unresolved = conflicting.copy(startDate = "1997")
        collapseCorroboratedSearchDuplicates(listOf(kitsu, updates, unresolved)) shouldBe
            listOf(kitsu, updates, unresolved)
    }

    @Test
    fun `native creator aliases bridge romanization for presentation without replacing credits`() {
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
        )
        val updates = kitsu.copy(
            provider = "mangaupdates",
            providerId = "55099564912",
            startDate = "1997",
            authors = listOf("ODA Eiichiro"),
        )
        val bangumi = kitsu.copy(
            provider = "bangumi",
            providerId = "3510",
            authors = listOf("尾田栄一郎"),
        )
        val rows = listOf(kitsu, updates, bangumi)
        collapseCorroboratedSearchDuplicates(rows) shouldBe rows
        val aliases = mapOf(
            (updates.provider to updates.providerId) to listOf(
                SearchCreatorAliasGroup(CreatorCreditRole.AUTHOR, setOf("ODA Eiichiro", "ODA Eiichirou")),
            ),
            (bangumi.provider to bangumi.providerId) to listOf(
                SearchCreatorAliasGroup(CreatorCreditRole.AUTHOR, setOf("尾田栄一郎", "Oda Eiichirou")),
            ),
        )
        val projected = applySearchDuplicateEvidence(rows, emptyMap(), collapse = true, creatorAliases = aliases)
        projected shouldBe listOf(kitsu)
        projected.single().authors shouldBe kitsu.authors
        projected.single().externalIds shouldBe emptyMap()
        applySearchDuplicateEvidence(
            rows,
            emptyMap(),
            collapse = true,
            creatorAliases =
            aliases +
                (
                    (bangumi.provider to bangumi.providerId) to
                        listOf(SearchCreatorAliasGroup(CreatorCreditRole.AUTHOR, setOf("Unrelated", "Oda Eiichirou")))
                    ),
        ) shouldBe rows
    }

    @Test
    fun `complete creator set equivalence accepts only one to one published name variants`() {
        areEquivalentCatalogCreatorSets(listOf("Xian Zhe Xu"), listOf("Xu Xian Zhe")) shouldBe true
        areEquivalentCatalogCreatorSets(listOf("KANG Mikang"), listOf("Mikang Kang")) shouldBe true
        areEquivalentCatalogCreatorSets(listOf("SAM"), listOf("Sam (삼)")) shouldBe true
        areEquivalentCatalogCreatorSets(listOf("Sam (II)"), listOf("Sam")) shouldBe false
        areEquivalentCatalogCreatorSets(listOf("Xu Xian Zhe", "Second Author"), listOf("Xian Zhe Xu")) shouldBe false
        areEquivalentCatalogCreatorSets(listOf("Same", "Same"), listOf("Same", "Same")) shouldBe false
    }

    @Test
    fun `creator role conflicts block adjacent year presentation and principal edition selection`() {
        val main = CatalogItem(
            provider = "mal",
            providerId = "principal",
            title = "The Fable",
            format = CatalogItemFormat.MANGA,
            startDate = "2014",
            chapterCount = 240,
            volumeCount = 22,
            authors = listOf("Katsuhisa Minami"),
            artists = listOf("Artist A"),
            coverUrl = "https://example.test/cover.jpg",
        )
        val extras = main.copy(
            provider = "shikimori",
            providerId = "extras",
            titles = mapOf("alias" to "The Fable Omakes"),
            startDate = "2018",
            chapterCount = 16,
            volumeCount = 1,
            artists = listOf("Artist B"),
        )
        selectExplicitPrincipalEdition("The Fable", listOf(main, extras)) shouldBe null

        val adjacent = main.copy(
            provider = "kitsu",
            providerId = "adjacent",
            startDate = "2015",
            artists = listOf("Artist B"),
        )
        collapseFastCatalogPresentation(listOf(main, adjacent)) shouldBe listOf(main, adjacent)
    }

    @Test
    fun `same title year and creator do not collapse incompatible extents without a published identity`() {
        val main = CatalogItem(
            provider = "mal",
            providerId = "extent-main",
            title = "Same Work",
            format = CatalogItemFormat.MANGA,
            startDate = "2020-01-01",
            chapterCount = 120,
            volumeCount = 10,
            authors = listOf("Creator"),
            coverUrl = "https://example.test/shared-cover.jpg",
        )
        val other = main.copy(
            provider = "kitsu",
            providerId = "extent-other",
            chapterCount = 60,
            volumeCount = 5,
        )
        collapseCorroboratedSearchDuplicates(listOf(main, other)) shouldBe listOf(main, other)
        collapseFastCatalogPresentation(listOf(main, other)) shouldBe listOf(main, other)

        val publishedPeer = other.copy(externalIds = mapOf("mal" to "extent-main"))
        collapseCorroboratedSearchDuplicates(listOf(main, publishedPeer)) shouldBe listOf(main)
        collapseFastCatalogPresentation(listOf(main, publishedPeer)) shouldBe listOf(main)
    }

    @Test
    fun `fast grouping keeps conflicting full dates even within the same year`() {
        val first = naruto.copy(startDate = "2020-01-01", authors = listOf("Creator"))
        val other = first.copy(provider = "kitsu", providerId = "other", startDate = "2020-06-01")
        collapseFastCatalogPresentation(listOf(first, other)) shouldBe listOf(first, other)
        val yearOnly = other.copy(startDate = "2020")
        collapseFastCatalogPresentation(listOf(first, yearOnly)) shouldBe listOf(first)
    }

    @Test
    fun `author and artist names cannot corroborate across credit roles`() {
        val author = CatalogItem(
            provider = "mal",
            providerId = "role-author",
            title = "Shared title",
            format = CatalogItemFormat.MANGA,
            startDate = "2020",
            authors = listOf("Eiichiro Oda"),
        )
        val artist = author.copy(
            provider = "bangumi",
            providerId = "role-artist",
            authors = emptyList(),
            artists = listOf("尾田栄一郎"),
        )
        val artistAlias = mapOf(
            (artist.provider to artist.providerId) to listOf(
                SearchCreatorAliasGroup(CreatorCreditRole.ARTIST, setOf("尾田栄一郎", "Oda Eiichirou")),
            ),
        )
        collapseCorroboratedSearchDuplicates(listOf(author, artist)) shouldBe listOf(author, artist)
        applySearchDuplicateEvidence(
            listOf(author, artist),
            emptyMap(),
            collapse = true,
            creatorAliases = artistAlias,
        ) shouldBe listOf(author, artist)

        val crossed = artist.copy(authors = listOf("Different author"), artists = listOf("Eiichiro Oda"))
        collapseCorroboratedSearchDuplicates(listOf(author, crossed)) shouldBe listOf(author, crossed)
        val missingRole = author.copy(
            provider = "kitsu",
            providerId = "role-missing",
            authors = emptyList(),
            artists = listOf("Eiichiro Oda"),
        )
        collapseCorroboratedSearchDuplicates(listOf(author, missingRole)) shouldBe listOf(author, missingRole)
    }

    @Test
    fun `alternate names corroborate duplicate records without requiring same display title`() {
        val first = naruto.copy(startDate = "1999", authors = listOf("Masashi Kishimoto"))
        val alternate = first.copy(
            provider = "kitsu",
            providerId = "35",
            title = "ナルト",
            titles = mapOf("en" to "Naruto"),
        )
        collapseCorroboratedSearchDuplicates(listOf(first, alternate)) shouldBe listOf(first)

        val unknownYear = alternate.copy(startDate = null)
        collapseCorroboratedSearchDuplicates(listOf(first, unknownYear)) shouldBe listOf(first, unknownYear)
        val detailed = unknownYear.copy(startDate = "1999")
        applySearchDuplicateEvidence(
            listOf(first, unknownYear),
            mapOf((unknownYear.provider to unknownYear.providerId) to detailed),
            collapse = true,
        ) shouldBe listOf(first)
    }

    @Test
    fun `discover removes a corroborated work from later shelves but keeps a distinct title`() {
        val trending = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
            externalIds = mapOf("mal" to "21"),
        )
        val popular = CatalogItem(
            provider = "bangumi",
            providerId = "3510",
            title = "ONE PIECE",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("ODA Eiichiro"),
            externalIds = mapOf("mal" to "21"),
        )
        val episode = CatalogItem(
            provider = "kitsu",
            providerId = "41032",
            title = "One Piece: Episode A",
            format = CatalogItemFormat.MANGA,
            startDate = "2020",
            authors = listOf("Eiichiro Oda"),
        )

        val result = deduplicateCatalogItemsAcrossSections(
            listOf(listOf(trending), listOf(popular, episode)),
        )
        result.map { section -> section.map { it.provider to it.providerId } } shouldBe
            listOf(listOf("kitsu" to "38"), listOf("kitsu" to "41032"))
        result[0].single().title shouldBe trending.title
        result[1].single().title shouldBe episode.title
    }

    @Test
    fun `discover removes the same sparse provider record from later shelves`() {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
        )

        val result = deduplicateCatalogItemsAcrossSections(
            listOf(listOf(item), listOf(item.copy())),
        )
        result.map { section -> section.map { it.provider to it.providerId } } shouldBe
            listOf(listOf("kitsu" to "38"), emptyList())
    }

    @Test
    fun `discover uses exact published crosswalks when metadata is too sparse for corroboration`() {
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "21"),
        )
        val mal = CatalogItem(
            provider = "mal",
            providerId = "21",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
        )

        val result = deduplicateCatalogItemsAcrossSections(
            listOf(listOf(kitsu), listOf(mal)),
        )
        result.map { section -> section.map { it.provider to it.providerId } } shouldBe
            listOf(listOf("kitsu" to "38"), emptyList())
        result.first().single().externalIds["mal"] shouldBe "21"
    }

    @Test
    fun `discover preserves same-title candidates with contradictory external identities`() {
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
            externalIds = mapOf("mal" to "21"),
        )
        val bangumi = CatalogItem(
            provider = "bangumi",
            providerId = "3510",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
            externalIds = mapOf("mal" to "99"),
        )

        val result = deduplicateCatalogItemsAcrossSections(
            listOf(listOf(kitsu), listOf(bangumi)),
        )
        result.map { section -> section.map { it.provider to it.providerId } } shouldBe
            listOf(listOf("kitsu" to "38"), listOf("bangumi" to "3510"))
        result[0].single().externalIds["mal"] shouldBe "21"
        result[1].single().externalIds["mal"] shouldBe "99"
    }

    @Test
    fun `discover preserves a known format conflict even when external IDs overlap`() {
        val manga = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "21"),
        )
        val novel = CatalogItem(
            provider = "mal",
            providerId = "21",
            title = "One Piece",
            format = CatalogItemFormat.NOVEL,
        )

        deduplicateCatalogItemsAcrossSections(
            listOf(listOf(manga), listOf(novel)),
        ) shouldBe listOf(listOf(manga), listOf(novel))
    }

    @Test
    fun `discover keeps uncorroborated same-title rows from independent providers`() {
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997",
        )
        val mal = CatalogItem(
            provider = "mal",
            providerId = "21",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997",
        )

        val result = deduplicateCatalogItemsAcrossSections(
            listOf(listOf(kitsu), listOf(mal)),
        )
        result.map { section -> section.map { it.provider to it.providerId } } shouldBe
            listOf(listOf("kitsu" to "38"), listOf("mal" to "21"))
    }

    // A verified crosswalk must not override conflicting publication dates.
    @Test
    fun `discover preserves publication-date conflicts despite a shared provider ID`() {
        val first = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            externalIds = mapOf("mal" to "21"),
        )
        val differentYear = CatalogItem(
            provider = "mal",
            providerId = "21",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "2020-01-01",
        )
        val differentFullDate = differentYear.copy(startDate = "1997-12-24")

        deduplicateCatalogItemsAcrossSections(
            listOf(listOf(first), listOf(differentYear)),
        ) shouldBe listOf(listOf(first), listOf(differentYear))
        deduplicateCatalogItemsAcrossSections(
            listOf(listOf(first), listOf(differentFullDate)),
        ) shouldBe listOf(listOf(first), listOf(differentFullDate))
    }

    @Test
    fun `discover keeps rating evidence from an exact crosswalk on the first shelf card`() {
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "21"),
        )
        val malScore = CatalogScore(
            provider = "mal",
            value = 9.2,
            maxValue = 10.0,
        )
        val mal = CatalogItem(
            provider = "mal",
            providerId = "21",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            score = malScore,
        )

        val visible = deduplicateCatalogItemsAcrossSections(
            listOf(listOf(kitsu), listOf(mal)),
        ).first().single()

        visible.provider shouldBe "kitsu"
        visible.providerId shouldBe "38"
        visible.externalIds["mal"] shouldBe "21"
        visible.scores.map { it.provider } shouldBe listOf("mal")
        visible.scores.single().value shouldBe 9.2
    }

    @Test
    fun `fast grouping tolerates alternate wording but keeps sequels and side stories separate`() {
        val myHero = CatalogItem(
            "mal",
            "hero",
            "My Hero Academia",
            format = CatalogItemFormat.MANGA,
            startDate = "2014-07-07",
            authors = listOf("Kohei Horikoshi"),
        )
        val bokuHero = myHero.copy(provider = "kitsu", providerId = "hero-alt", title = "Boku no Hero Academia")
        collapseFastCatalogPresentation(listOf(myHero, bokuHero)) shouldBe listOf(myHero)

        val uncorroborated = bokuHero.copy(startDate = null, authors = emptyList())
        collapseFastCatalogPresentation(listOf(myHero, uncorroborated)) shouldBe listOf(myHero)

        val blackClover = CatalogItem(
            "mal",
            "clover",
            "Black Clover",
            format = CatalogItemFormat.MANGA,
            startDate = "2015",
            authors = listOf("Yuki Tabata"),
        )
        val blackCloverTwo = blackClover.copy(provider = "kitsu", providerId = "clover-two", title = "Black Clover II")
        collapseFastCatalogPresentation(listOf(blackClover, blackCloverTwo)) shouldBe
            listOf(blackClover, blackCloverTwo)

        val onePiece = CatalogItem(
            "mal",
            "one-piece",
            "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997",
            authors = listOf("Eiichiro Oda"),
        )
        val episode = onePiece.copy(provider = "kitsu", providerId = "episode-a", title = "One Piece: Episode A")
        collapseFastCatalogPresentation(listOf(onePiece, episode)) shouldBe listOf(onePiece, episode)
    }

    @Test
    fun `fast grouping works without remote details and preserves native identity`() {
        val onePiece = CatalogItem("mal", "1", "One Piece", format = CatalogItemFormat.MANGA, startDate = "1997")
        val other = onePiece.copy(provider = "mangaupdates", providerId = "other", startDate = "1997-07-22")
        val translated = onePiece.copy(
            provider = "bangumi",
            providerId = "translated",
            title = "航海王",
            titles = mapOf("en" to "One Piece"),
        )
        val rows = listOf(onePiece, other, translated)
        collapseFastCatalogPresentation(rows) shouldBe listOf(onePiece)
        collapseFastCatalogPresentation(rows).single().externalIds shouldBe emptyMap()
    }

    @Test
    fun closeTitleTyposCollapseWithoutDateOrCreatorEvidence() {
        val onePiece = CatalogItem(
            "mal",
            "one-piece",
            "One Piece",
            format = CatalogItemFormat.MANGA,
        )
        val typo = onePiece.copy(
            provider = "kitsu",
            providerId = "one-pice",
            title = "One Pice",
        )

        collapseFastCatalogPresentation(listOf(onePiece, typo)) shouldBe listOf(onePiece)

        val mangaLabel = onePiece.copy(
            provider = "bangumi",
            providerId = "one-piece-manga",
            title = "One Piece Manga",
        )
        collapseFastCatalogPresentation(listOf(onePiece, mangaLabel)) shouldBe listOf(onePiece)

        val dragonBall = CatalogItem("mal", "dragon-ball", "Dragon Ball", format = CatalogItemFormat.MANGA)
        val dragonBallZ = dragonBall.copy(provider = "kitsu", providerId = "dragon-ball-z", title = "Dragon Ball Z")
        collapseFastCatalogPresentation(listOf(dragonBall, dragonBallZ)) shouldBe listOf(dragonBall, dragonBallZ)
    }

    @Test
    fun fast_title_grouping_recovers_compact_and_accent_variants_without_network() {
        val original = CatalogItem("mal", "21", "One Piece", format = CatalogItemFormat.MANGA)
        val compact = original.copy(provider = "kitsu", providerId = "38", title = "OnePiece")
        val accented = CatalogItem("mal", "2", "Pokémon", format = CatalogItemFormat.MANGA)
        val plain = accented.copy(provider = "kitsu", providerId = "3", title = "Pokemon")

        collapseFastCatalogPresentation(listOf(original, compact, accented, plain)) shouldBe
            listOf(original, accented)
    }

    @Test
    fun fast_title_grouping_ignores_crosswalk_conflicts_without_merging_source_identities() {
        val original = CatalogItem(
            provider = "mal",
            providerId = "21",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
            externalIds = mapOf("kitsu" to "38", "mangaupdates" to "55099564912"),
        )
        val conflicting = CatalogItem(
            provider = "kitsu",
            providerId = "99",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
            externalIds = mapOf("mal" to "99"),
            hasIdentityConflict = true,
        )

        collapseFastCatalogPresentation(listOf(original, conflicting)) shouldBe listOf(original)
        collapseFastCatalogPresentation(listOf(original, conflicting)).single().externalIds shouldBe
            original.externalIds
    }

    @Test
    fun `shared aliases cannot hide an explicitly numbered volume or a sequel`() {
        val original = CatalogItem(
            "mal",
            "main",
            "Akame ga Kill!",
            format = CatalogItemFormat.MANGA,
        )
        val extra = original.copy(
            provider = "kitsu",
            providerId = "extra",
            title = "Akame ga Kill! 1.5",
            titles = mapOf("alias" to original.title),
        )
        val sequel = extra.copy(providerId = "sequel", title = "Akame ga Kill! II")
        collapseFastCatalogPresentation(listOf(original, extra, sequel)) shouldBe
            listOf(original, extra, sequel)
    }

    @Test
    fun `quarantined localized row never replaces a clean visible representative`() {
        val clean = CatalogItem(
            "mal",
            "main",
            "The Boxer",
            format = CatalogItemFormat.MANHWA,
        )
        val localized = clean.copy(
            provider = "hikka",
            providerId = "localized",
            title = "Боксер",
            titles = mapOf("en" to clean.title),
            externalIds = mapOf("kitsu" to "other", "bangumi" to "other"),
            hasIdentityConflict = true,
        )
        val projection = collapseFastCatalogPresentationWithGroups(listOf(localized, clean))
        projection.items shouldBe listOf(clean)
        projection.groups.single().suppressed shouldBe listOf(localized)
        projection.items.single().externalIds shouldBe emptyMap()
    }

    @Test
    fun fast_title_grouping_accepts_unknown_formats_and_duplicate_provider_records() {
        val original = CatalogItem(
            "mal",
            "21",
            "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997",
        )
        val unknownFormat = original.copy(
            provider = "kitsu",
            providerId = "38",
            format = CatalogItemFormat.UNKNOWN,
        )
        val sameProviderDuplicate = original.copy(providerId = "21-edition")

        collapseFastCatalogPresentation(listOf(original, unknownFormat, sameProviderDuplicate)) shouldBe
            listOf(original)
    }

    @Test
    fun fast_grouping_preserves_clear_year_format_creator_and_sequel_distinctions() {
        val original = naruto.copy(startDate = "1999", authors = listOf("Creator A"))
        val other = original.copy(provider = "kitsu", providerId = "other")
        val conflicts = listOf(
            other.copy(startDate = "2000"),
            other.copy(format = CatalogItemFormat.NOVEL),
            other.copy(authors = listOf("Creator B")),
            other.copy(title = "Naruto Gaiden"),
        )
        conflicts.forEach { conflict ->
            collapseFastCatalogPresentation(listOf(original, conflict)) shouldBe listOf(original, conflict)
        }
    }

    @Test
    fun `punctuation variants can be corroborated without merging IDs or hiding numbered editions`() {
        val original = CatalogItem(
            "mal",
            "main",
            "To LOVE-Ru",
            format = CatalogItemFormat.MANGA,
            startDate = "2006",
            authors = listOf("Creator A"),
        )
        val compact = original.copy(provider = "mangaupdates", providerId = "other", title = "To LOVEru")
        collapseCorroboratedSearchDuplicates(listOf(original, compact)) shouldBe listOf(original)
        val sparse = compact.copy(authors = emptyList())
        collapseCorroboratedSearchDuplicates(listOf(original, sparse)) shouldBe listOf(original, sparse)
        val sequel = compact.copy(title = "To LOVE-Ru II", titles = mapOf("alias" to original.title))
        collapseCorroboratedSearchDuplicates(listOf(original, sequel)) shouldBe listOf(original, sequel)
        val numbered = sequel.copy(title = "To LOVE-Ru 12")
        collapseFastCatalogPresentation(listOf(original, numbered)) shouldBe listOf(original, numbered)
        collapseCorroboratedSearchDuplicates(listOf(original, numbered)) shouldBe listOf(original, numbered)
    }

    @Test
    fun `corroborated adjacent publication years group only for display and retain native identity`() {
        val original = CatalogItem(
            "mal",
            "work-a",
            "Example serial",
            format = CatalogItemFormat.MANHWA,
            startDate = "2010",
            authors = listOf("Creator A"),
            coverUrl = "https://example.test/cover.jpg",
            chapterCount = 100,
        )
        val alternate = original.copy(provider = "kitsu", providerId = "work-b", startDate = "2011-01-10")
        val projection = collapseFastCatalogPresentationWithGroups(listOf(original, alternate))
        projection.items shouldBe listOf(original)
        projection.groups.single().suppressed shouldBe listOf(alternate)
        val canonical = mergeSearchCatalogItemsByVerifiedIdentity(listOf(original, alternate))
        canonical.map { it.provider to it.providerId } shouldBe listOf("mal" to "work-a", "kitsu" to "work-b")
        canonical.map { it.externalIds } shouldBe listOf(
            mapOf("mal" to "work-a"),
            mapOf("kitsu" to "work-b"),
        )
        val distinct = listOf(
            alternate.copy(chapterCount = 101),
            alternate.copy(coverUrl = "https://example.test/other.jpg"),
            alternate.copy(authors = emptyList()),
            alternate.copy(hasIdentityConflict = true),
            alternate.copy(startDate = "2012"),
            alternate.copy(externalIds = mapOf("mal" to "different")),
            alternate.copy(title = "Example serial II", titles = mapOf("alias" to original.title)),
        )
        distinct.forEach { candidate ->
            collapseFastCatalogPresentation(listOf(original, candidate)) shouldBe listOf(original, candidate)
        }
        val fullDate = original.copy(startDate = "2010-02-01")
        collapseFastCatalogPresentation(listOf(fullDate, alternate)) shouldBe listOf(fullDate, alternate)
    }

    @Test
    fun fast_presentation_projection_exposes_representative_and_suppressed_rows_without_changing_output() {
        val representative = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "21", "bangumi" to "3510"),
        )
        val suppressed = CatalogItem(
            provider = "mal",
            providerId = "21",
            title = "OnePiece",
            format = CatalogItemFormat.MANGA,
            score = CatalogScore(provider = "mal", value = 8.9, maxValue = 10.0),
        )
        val rows = listOf(suppressed, representative)

        val projection = collapseFastCatalogPresentationWithGroups(rows)

        projection.items shouldBe collapseFastCatalogPresentation(rows)
        projection.items shouldBe listOf(representative)
        projection.groups shouldBe listOf(
            CatalogPresentationGroup(
                representative = representative,
                suppressed = listOf(suppressed),
            ),
        )
    }

    @Test
    fun corroborated_hidden_native_rating_is_recovered_without_inferring_identity() {
        val original = naruto.copy(
            startDate = "1999",
            authors = listOf("Masashi Kishimoto"),
            score = CatalogScore("mal", 8.4, 10.0),
            scores = listOf(CatalogScore("mal", 8.4, 10.0)),
        )
        val hidden = original.copy(
            provider = "kitsu",
            providerId = "35",
            score = CatalogScore("kitsu", 80.0),
            scores = listOf(CatalogScore("kitsu", 80.0), CatalogScore("hikka", 90.0)),
        )
        val rows = listOf(original, hidden)
        val result = retainCorroboratedPresentationScores(collapseFastCatalogPresentationWithGroups(rows), rows)
            .single()

        result.providerId shouldBe original.providerId
        result.externalIds shouldBe original.externalIds
        result.scores.map { it.provider } shouldBe listOf("mal", "kitsu")
        result.scores.last().identityEvidence shouldBe RatingIdentityEvidence.CORROBORATED_RATING_ONLY
        result.tsuzukiRating shouldBe null
    }

    @Test
    fun title_only_and_ambiguous_hidden_ratings_are_not_recovered() {
        val original = naruto.copy(score = CatalogScore("mal", 8.4, 10.0))
        val hidden = CatalogItem(
            "kitsu",
            "35",
            "Naruto",
            format = CatalogItemFormat.MANGA,
            score = CatalogScore("kitsu", 80.0),
        )
        val sparse = listOf(original, hidden)
        retainCorroboratedPresentationScores(collapseFastCatalogPresentationWithGroups(sparse), sparse) shouldBe
            listOf(original)

        val credited = original.copy(startDate = "1999", authors = listOf("Masashi Kishimoto"))
        val corroborated = hidden.copy(startDate = credited.startDate, authors = credited.authors)
        val ambiguous = listOf(credited, corroborated, corroborated.copy(providerId = "36"))
        retainCorroboratedPresentationScores(
            collapseFastCatalogPresentationWithGroups(ambiguous),
            ambiguous,
        ) shouldBe listOf(credited)
    }

    @Test
    fun `serial display tolerates one day and chapter drift without importing peer ids`() {
        val anchor = naruto.copy(
            authors = listOf("Yeon Lee"),
            artists = listOf("Yeon Lee"),
            volumeCount = 7,
            chapterCount = 26,
            startDate = "2018-05-04",
        )
        val peer = anchor.copy(
            provider = "kitsu",
            providerId = "54325",
            authors = listOf("Lee Yeon"),
            startDate = "2018-05-03",
            chapterCount = 129,
        )
        fun project(other: CatalogItem) = applySearchDuplicateEvidence(
            listOf(anchor, other),
            listOf(anchor, other).associateBy { it.provider to it.providerId },
            collapse = true,
        )
        project(peer).single().externalIds shouldBe anchor.externalIds
        conflictsVerifiedPublicationDate(anchor, peer) shouldBe true
        project(peer.copy(volumeCount = 8)).size shouldBe 2
        project(peer.copy(artists = emptyList())).size shouldBe 2
        project(peer.copy(startDate = "2018-05-02")).size shouldBe 2
        project(peer.copy(externalIds = mapOf("mal" to "99"))).size shouldBe 2
        project(peer.copy(hasIdentityConflict = true)).size shouldBe 2
    }
}
