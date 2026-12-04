package tachiyomi.domain.tsuzuki.catalog.interactor

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCredit
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCreditRecord
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCreditStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import java.io.IOException

/** Test fixtures exercise the identity policy, not live catalog availability. */
class ResolveMangaAllIndependentCatalogIdentityTest {

    @Test
    fun `no enabled independent catalogs is unavailable not no-match`() = runTest {
        val result = ResolveMangaAllIndependentCatalogIdentity(registry()).execute("Any Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNAVAILABLE
        result.identity shouldBe null
    }

    @Test
    fun `a real catalog integration result must be verified by its own detail endpoint`() = runTest {
        val mal = source(
            "mal",
            search = { CatalogPage(listOf(item("mal", "42", "WORK", authors = listOf("Search Only"))), false) },
            detail = { item("mal", "42", "Work", authors = listOf("Verified Creator")) },
        )
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        result.identity?.provider shouldBe "mal"
        result.identity?.providerId shouldBe "42"
        result.identity?.authors shouldBe listOf("Verified Creator")
        result.catalogsQueried shouldBe 1
    }

    @Test
    fun `same title from two catalogs is ambiguous without verified crosswalk`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "Work")), false)
        }, detail = { error("Do not fetch details when identities conflict") })
        val mu = source("mangaupdates", search = {
            CatalogPage(listOf(item("mangaupdates", "71", "Work")), false)
        }, detail = { error("Do not fetch details when identities conflict") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal, mu)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_AMBIGUOUS
        result.candidateCount shouldBe 2
        result.identity shouldBe null
    }

    @Test
    fun `verified provider published crosswalk merges identities but not by title`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(
                listOf(item("mal", "42", "Work", externalIds = mapOf("mangaupdates" to "71"))),
                false,
            )
        }, detail = { item("mal", "42", "Work", authors = listOf("Real Creator")) })
        val mu = source("mangaupdates", search = {
            CatalogPage(listOf(item("mangaupdates", "71", "Work")), false)
        }, detail = { error("Not needed") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal, mu)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        result.candidateCount shouldBe 1
    }

    @Test
    fun `contradictory crosswalks cannot collapse two editions into a verified owner`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(
                listOf(item("mal", "42", "Work"), item("mal", "43", "Another edition")),
                false,
            )
        }, detail = { error("Conflicting component cannot authorize details") })
        val kitsu = source("kitsu", search = {
            CatalogPage(
                listOf(
                    item("kitsu", "71", "Work", externalIds = mapOf("mal" to "42", "mangaupdates" to "91")),
                    item("kitsu", "72", "Another edition", externalIds = mapOf("mal" to "43", "mangaupdates" to "91")),
                ),
                false,
            )
        }, detail = { error("Conflicting component cannot authorize details") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal, kitsu)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_AMBIGUOUS
        result.identity shouldBe null
    }

    @Test
    fun `same catalog crosswalk cannot contradict its own owner id`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "Work", externalIds = mapOf("mal" to "43"))), false)
        }, detail = { error("Conflicting self mapping cannot authorize details") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_AMBIGUOUS
        result.identity shouldBe null
    }

    @Test
    fun `independent exact detail credits disambiguate same title without using search credits`() = runTest {
        val catalog = source("mal", search = {
            CatalogPage(
                listOf(
                    item("mal", "42", "Work", authors = listOf("Wrong Search Author")),
                    item("mal", "43", "Work", authors = listOf("Expected Creator")),
                ),
                false,
            )
        }, detail = { id ->
            item("mal", id, "Work", authors = listOf(if (id == "42") "Creator Expected" else "Other Author"))
        })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog))
            .execute("Work", requiredCreatorNames = listOf("Expected Creator"))
        result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        result.identity?.providerId shouldBe "42"
        result.identity?.authors shouldBe listOf("Creator Expected")
    }

    @Test
    fun `uncredited or partially credited same title rival prevents edition selection`() = runTest {
        for (rival in listOf(emptyList(), listOf("Expected Author"))) {
            val catalog = source("mal", search = {
                CatalogPage(listOf(item("mal", "42", "Work"), item("mal", "43", "Work")), false)
            }, detail = { id ->
                val credits = if (id == "42") listOf("Expected Author", "Expected Artist") else rival
                item("mal", id, "Work", authors = credits)
            })
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog))
                .execute("Work", requiredCreatorNames = listOf("Expected Author", "Expected Artist"))
            result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_AMBIGUOUS
            result.identity shouldBe null
            result.constraintRejections shouldBe mapOf(
                MangaAllCatalogConstraintRejection.CREATOR_MISSING_OR_PARTIAL to 1,
            )
        }
    }

    @Test
    fun `edition extent distinguishes a completed short work from serial with same title and credits`() = runTest {
        val serial = item("shikimori", "42", "Work", authors = listOf("Creator")).copy(
            format = CatalogItemFormat.MANGA,
            chapterCount = 120,
            volumeCount = 12,
            status = CatalogItemStatus.COMPLETED,
        )
        val short = serial.copy(providerId = "43", chapterCount = 1, volumeCount = 1)
        val catalog = source("shikimori", search = {
            CatalogPage(listOf(short.copy(chapterCount = 120), serial.copy(chapterCount = 1)), false)
        }, detail = { id -> if (id == serial.providerId) serial else short })
        val resolver = ResolveMangaAllIndependentCatalogIdentity(registry(catalog))
        resolver.execute("Work", CatalogItemFormat.MANGA, requiredCreatorNames = listOf("Creator"))
            .status shouldBe MangaAllCatalogIdentityStatus.CATALOG_AMBIGUOUS
        val result = resolver.execute(
            "Work",
            CatalogItemFormat.MANGA,
            requiredCreatorNames = listOf("Creator"),
            editionExtent = MangaAllEditionExtent(minimumChapters = 2, minimumVolumes = 2),
        )
        result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        result.identity?.providerId shouldBe "42"
        result.constraintRejections shouldBe mapOf(MangaAllCatalogConstraintRejection.EXTENT_MISMATCH to 1)
    }

    @Test
    fun `missing extent or an unfinished rival cannot prove a different edition`() = runTest {
        val serial = item("shikimori", "42", "Work", authors = listOf("Creator")).copy(
            chapterCount = 120,
            status = CatalogItemStatus.COMPLETED,
        )
        val short = serial.copy(providerId = "43")
        for (rival in listOf(
            short.copy(chapterCount = null),
            short.copy(chapterCount = 0),
            short.copy(chapterCount = 1, status = CatalogItemStatus.ONGOING),
            short.copy(chapterCount = 1, status = CatalogItemStatus.UNKNOWN),
            short.copy(chapterCount = 120),
        )) {
            val catalog = source("shikimori", search = {
                CatalogPage(listOf(serial, rival), false)
            }, detail = { id -> if (id == serial.providerId) serial else rival })
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute(
                "Work",
                editionExtent = MangaAllEditionExtent(minimumChapters = 2),
            )
            result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_AMBIGUOUS
            result.identity shouldBe null
        }
    }

    @Test
    fun `extent alone cannot override incomplete search or select incompatible single candidate`() = runTest {
        val short = item("shikimori", "42", "Work").copy(
            chapterCount = 1,
            status = CatalogItemStatus.COMPLETED,
        )
        val complete = source("shikimori", search = { CatalogPage(listOf(short), false) }, detail = { short })
        val extent = MangaAllEditionExtent(minimumChapters = 2)
        ResolveMangaAllIndependentCatalogIdentity(registry(complete))
            .execute("Work", editionExtent = extent).status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        val incomplete = source("shikimori", search = {
            CatalogPage(listOf(short), true, totalCount = 400)
        }, detail = { error("Incomplete inventory cannot authorize an edition") })
        ResolveMangaAllIndependentCatalogIdentity(registry(incomplete))
            .execute("Work", editionExtent = extent).status shouldBe MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE
        shouldThrow<IllegalArgumentException> { MangaAllEditionExtent() }
        shouldThrow<IllegalArgumentException> { MangaAllEditionExtent(minimumChapters = 0) }
    }

    @Test
    fun `Japanese voicing marks remain distinct while width and Latin accents normalize`() = runTest {
        val catalog = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "かみ")), false)
        }, detail = { error("Distinct kana cannot authorize details") })
        ResolveMangaAllIndependentCatalogIdentity(registry(catalog))
            .execute("がみ").status shouldBe MangaAllCatalogIdentityStatus.CATALOG_NOT_FOUND
        val voiced = source("mal", search = {
            CatalogPage(listOf(item("mal", "43", "ガク")), false)
        }, detail = { id -> item("mal", id, "ガク") })
        ResolveMangaAllIndependentCatalogIdentity(registry(voiced))
            .execute("ｶﾞｸ").status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        (mangaAllCatalogCreatorKey("パク") == mangaAllCatalogCreatorKey("ハク")) shouldBe false
        mangaAllCatalogCreatorKey("Ryōko Kui") shouldBe mangaAllCatalogCreatorKey("Kui Ryoko")
    }

    @Test
    fun `one unavailable catalog makes a lone match incomplete and unsafe to promote`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "Work")), false)
        }, detail = { error("Cannot accept partial search") })
        val mu = source("mangaupdates", searchResult = {
            Result.failure(IllegalStateException("HTTP 403"))
        })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal, mu)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE
        result.identity shouldBe null
        result.catalogsFailed shouldBe 1
    }

    @Test
    fun `pagination must exhaust all pages before declaring one catalog identity`() = runTest {
        val offsets = mutableListOf<Int>()
        val mal = source("mal", search = { query ->
            offsets += query.offset
            if (query.offset == 0) {
                CatalogPage(listOf(item("mal", "42", "Work")), true)
            } else {
                CatalogPage(listOf(item("mal", "43", "Unrelated Work")), false)
            }
        }, detail = { item("mal", "42", "Work") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        // Advance by the number actually received, never skip real candidates.
        offsets shouldBe listOf(0, 1)
    }

    @Test
    fun `duplicate identity on terminal page cannot certify pagination`() = runTest {
        val mal = source("mal", search = { query ->
            CatalogPage(listOf(item("mal", "42", "Work")), query.offset == 0, totalCount = 2)
        }, detail = { error("Repeated page cannot authorize identity") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE
        result.identity shouldBe null
    }

    @Test
    fun `changing catalog total cannot certify pagination`() = runTest {
        val mal = source("mal", search = { query ->
            if (query.offset == 0) {
                CatalogPage(listOf(item("mal", "42", "Work")), true, totalCount = 3)
            } else {
                CatalogPage(listOf(item("mal", "43", "Unrelated Work")), false, totalCount = 2)
            }
        }, detail = { error("Changing total cannot authorize identity") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE
        result.identity shouldBe null
    }

    @Test
    fun `narrowed MangaUpdates manhwa lookup consumes eight real pages before verification`() = runTest {
        val offsets = mutableListOf<Int>()
        val mu = source("mangaupdates", search = { query ->
            offsets += query.offset
            query.format shouldBe CatalogItemFormat.MANHWA
            val rows = (query.offset until minOf(query.offset + query.limit, 176)).map { index ->
                item("mangaupdates", "${index + 1}", if (index == 175) "Work" else "Other $index")
                    .copy(format = CatalogItemFormat.MANHWA)
            }
            CatalogPage(rows, query.offset + rows.size < 176, totalCount = 176)
        }, detail = { id ->
            id shouldBe "176"
            item("mangaupdates", id, "Work", authors = listOf("Verified Creator"))
                .copy(format = CatalogItemFormat.MANHWA)
        })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mu))
            .execute("Work", CatalogItemFormat.MANHWA)
        result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        offsets shouldBe (0..7).map { it * 25 }
        result.identity?.providerId shouldBe "176"
    }

    @Test
    fun `narrowed Japanese catalogs exhaust additional pages without selecting prematurely`() = runTest {
        for (provider in listOf("mangaupdates", "shikimori")) {
            val offsets = mutableListOf<Int>()
            val catalog = source(provider, search = { query ->
                offsets += query.offset
                val rows = (query.offset until minOf(query.offset + query.limit, 176)).map { index ->
                    item(provider, "${index + 1}", if (index == 175) "Work" else "Other $index")
                        .copy(format = CatalogItemFormat.MANGA)
                }
                CatalogPage(rows, query.offset + rows.size < 176, totalCount = 176)
            }, detail = { id ->
                id shouldBe "176"
                item(provider, id, "Work", authors = listOf("Verified Creator")).copy(format = CatalogItemFormat.MANGA)
            })
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog))
                .execute("Work", CatalogItemFormat.MANGA)
            result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
            offsets shouldBe (0..7).map { it * 25 }
        }
    }

    @Test
    fun `Kitsu identity lookup respects twenty record pages`() = runTest {
        val offsets = mutableListOf<Int>()
        val kitsu = source("kitsu", search = { query ->
            query.limit shouldBe 20
            offsets += query.offset
            val rows = (query.offset until minOf(query.offset + query.limit, 21)).map { index ->
                item("kitsu", "${index + 1}", if (index == 20) "Work" else "Other $index")
                    .copy(format = CatalogItemFormat.MANGA)
            }
            CatalogPage(rows, query.offset + rows.size < 21, totalCount = 21)
        }, detail = { id ->
            item("kitsu", id, "Work", authors = listOf("Verified Creator")).copy(format = CatalogItemFormat.MANGA)
        })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(kitsu)).execute("Work", CatalogItemFormat.MANGA)
        result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        offsets shouldBe listOf(0, 20)
    }

    @Test
    fun `oversized advertised catalog total stops after first page without accepting its exact match`() = runTest {
        val offsets = mutableListOf<Int>()
        val mu = source("mangaupdates", search = { query ->
            offsets += query.offset
            CatalogPage(
                listOf(item("mangaupdates", "42", "Work").copy(format = CatalogItemFormat.MANHWA)),
                hasNextPage = true,
                totalCount = 8_574,
            )
        }, detail = { error("Incomplete search cannot authorize identity") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mu))
            .execute("Work", CatalogItemFormat.MANHWA)
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE
        result.identity shouldBe null
        result.catalogsFailed shouldBe 0
        offsets shouldBe listOf(0)
    }

    @Test
    fun `detail cannot change requested manhwa into a novel or unknown format`() = runTest {
        for (format in listOf(CatalogItemFormat.NOVEL, CatalogItemFormat.UNKNOWN)) {
            val mu = source("mangaupdates", search = {
                CatalogPage(listOf(item("mangaupdates", "42", "Work").copy(format = CatalogItemFormat.MANHWA)), false)
            }, detail = {
                item("mangaupdates", it, "Work").copy(format = format)
            })
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(mu))
                .execute("Work", CatalogItemFormat.MANHWA)
            result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
            result.identity shouldBe null
        }
    }

    @Test
    fun `unbounded catalog cursor is incomplete instead of claiming full match`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "Work")), true)
        }, detail = { error("Truncated inventory cannot be verified") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE
        result.identity shouldBe null
    }

    @Test
    fun `terminal catalog page contradicting its real total count is incomplete`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "Work")), false, totalCount = 30)
        }, detail = { error("Never certify a partial catalog response") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE
        result.identity shouldBe null
    }

    @Test
    fun `duplicate enabled catalog registration is not silently reduced to the first one`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "Work")), false)
        }, detail = { error("Conflicting registrations cannot authorize an identity") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal, mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE
        result.identity shouldBe null
    }

    @Test
    fun `detail endpoint cannot contradict a provider-published external id crosswalk`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "Work", externalIds = mapOf("mangaupdates" to "71"))), false)
        }, detail = {
            item("mal", "42", "Work", externalIds = mapOf("mangaupdates" to "different"))
        })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        result.identity shouldBe null
    }

    @Test
    fun `blank external id keys cannot connect unrelated works in the conflict graph`() = runTest {
        val malformedCrosswalks = listOf(
            mapOf("kitsu" to ""),
            mapOf("" to "81"),
        )
        for (crosswalk in malformedCrosswalks) {
            val target = item("mal", "42", "Work", externalIds = crosswalk)
            val unrelated = item("mal", "43", "Different Work", externalIds = crosswalk)
            val catalog = source(
                "mal",
                search = { CatalogPage(listOf(target, unrelated), false) },
                detail = { id ->
                    target.copy(providerId = id, authors = listOf("Author"))
                },
            )
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute(
                "Work",
                requiredCreatorNames = listOf("Author"),
            )
            result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
            result.identity?.providerId shouldBe "42"
            result.detailRejections shouldBe emptyMap()
        }
    }

    @Test
    fun `new detail crosswalk cannot join contradictory observed identities`() = runTest {
        val row = item("mal", "42", "Work")
        val rival = item("mal", "43", "Another edition", externalIds = mapOf("mangaupdates" to "71"))
        val mal = source(
            "mal",
            search = { CatalogPage(listOf(row, rival), false) },
            detail = {
                row.copy(
                    authors = listOf("Author"),
                    externalIds = mapOf("mangaupdates" to "71"),
                )
            },
        )
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute(
            "Work",
            requiredCreatorNames = listOf("Author"),
        )
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        result.identity shouldBe null
        result.detailRejections shouldBe mapOf(MangaAllCatalogDetailRejection.CROSSWALK_CONFLICT to 1)
    }

    @Test
    fun `detail graph conflict blocks creator disambiguation across candidate owners`() = runTest {
        val malRow = item("mal", "42", "Work")
        val muRow = item("mangaupdates", "71", "Work")
        val mal = source(
            "mal",
            search = { CatalogPage(listOf(malRow), false) },
            detail = {
                malRow.copy(
                    authors = listOf("Author"),
                    externalIds = mapOf("mangaupdates" to "71", "kitsu" to "81"),
                )
            },
        )
        val mu = source(
            "mangaupdates",
            search = { CatalogPage(listOf(muRow), false) },
            detail = {
                muRow.copy(
                    authors = listOf("Other Author"),
                    externalIds = mapOf("kitsu" to "82"),
                )
            },
        )
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal, mu)).execute(
            "Work",
            requiredCreatorNames = listOf("Author"),
        )
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        result.identity shouldBe null
        result.detailRejections shouldBe mapOf(MangaAllCatalogDetailRejection.CROSSWALK_CONFLICT to 2)
    }

    @Test
    fun `new consistent detail crosswalk preserves exact identity`() = runTest {
        val row = item("mal", "42", "Work")
        val mal = source(
            "mal",
            search = { CatalogPage(listOf(row), false) },
            detail = { row.copy(authors = listOf("Author"), externalIds = mapOf("kitsu" to "81")) },
        )
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute(
            "Work",
            requiredCreatorNames = listOf("Author"),
        )
        result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        result.identity?.externalIds shouldBe mapOf("kitsu" to "81")
        result.detailRejections shouldBe emptyMap()
    }

    @Test
    fun `detail endpoint must confirm the same provider and exact external id`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "Work")), false)
        }, detail = { item("mal", "99", "Work") })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        result.identity shouldBe null
    }

    @Test
    fun `native title retrieval hint never replaces requested identity and needs detail corroboration`() = runTest {
        val searchItem = item("mangaupdates", "42", "Requested Work")
        val nativeTitle = "원래 제목"
        val detail = searchItem.copy(titles = mapOf("native" to nativeTitle), authors = listOf("Verified Creator"))
        val mu = source("mangaupdates", search = {
            it.query shouldBe nativeTitle
            CatalogPage(listOf(searchItem), false)
        }, detail = { detail })
        ResolveMangaAllIndependentCatalogIdentity(registry(mu))
            .execute("Requested Work", searchTitle = nativeTitle).status shouldBe MangaAllCatalogIdentityStatus.RESOLVED

        val wrong = source("mangaupdates", search = {
            CatalogPage(listOf(searchItem.copy(title = nativeTitle)), false)
        }, detail = { error("Native hint alone cannot authorize the requested title") })
        ResolveMangaAllIndependentCatalogIdentity(registry(wrong))
            .execute("Requested Work", searchTitle = nativeTitle).status shouldBe
            MangaAllCatalogIdentityStatus.CATALOG_NOT_FOUND

        val noNative = source("mangaupdates", search = {
            CatalogPage(listOf(searchItem), false)
        }, detail = { searchItem })
        ResolveMangaAllIndependentCatalogIdentity(registry(noNative))
            .execute("Requested Work", searchTitle = nativeTitle).status shouldBe
            MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
    }

    @Test
    fun `detail rejections preserve closed causes without weakening identity or creator constraints`() = runTest {
        for (provider in listOf("mangaupdates", "shikimori", "mal", "kitsu")) {
            val row = withVerifiedKitsuCredits(
                item(provider, "42", "Work").copy(
                    format = CatalogItemFormat.MANGA,
                    authors = listOf("Writer", "Artist"),
                    titles = mapOf("native" to "Native"),
                    externalIds = mapOf(provider to "42"),
                ),
            )
            val cases = listOf(
                row.copy(providerId = "43") to MangaAllCatalogDetailRejection.OWNER_MISMATCH,
                row.copy(format = CatalogItemFormat.NOVEL) to MangaAllCatalogDetailRejection.FORMAT_MISMATCH,
                row.copy(externalIds = mapOf(provider to "99")) to MangaAllCatalogDetailRejection.CROSSWALK_CONFLICT,
                row.copy(title = "Other Work") to MangaAllCatalogDetailRejection.REQUESTED_TITLE_MISSING,
                row.copy(titles = emptyMap()) to MangaAllCatalogDetailRejection.RETRIEVAL_TITLE_MISSING,
            )
            for ((detail, reason) in cases) {
                val catalog = source(provider, search = { CatalogPage(listOf(row), false) }, detail = { detail })
                val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute(
                    "Work",
                    CatalogItemFormat.MANGA,
                    searchTitle = "Native",
                    requiredCreatorNames = listOf("Writer", "Artist"),
                )
                result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
                result.identity shouldBe null
                result.detailRejections shouldBe mapOf(reason to 1)
            }
            val valid = source(provider, search = { CatalogPage(listOf(row), false) }, detail = { row })
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(valid)).execute(
                "Work",
                CatalogItemFormat.MANGA,
                searchTitle = "Native",
                requiredCreatorNames = listOf("Writer", "Artist"),
            )
            result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
            result.detailRejections shouldBe emptyMap()
        }
    }

    @Test
    fun `unavailable details retry only the same catalog owner and ID`() = runTest {
        for (provider in listOf("mangaupdates", "shikimori", "mal", "kitsu")) {
            val row = item(provider, "42", "Work", authors = listOf("Writer"))
            var calls = 0
            val catalog = source(
                provider,
                search = { CatalogPage(listOf(row), false) },
                detailResult = { id ->
                    id shouldBe "42"
                    calls++
                    if (calls < 3) {
                        Result.failure(CatalogError.NetworkError(IOException("Unavailable")))
                    } else {
                        Result.success(row)
                    }
                },
            )
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute("Work")
            result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
            result.identity?.providerId shouldBe "42"
            result.creatorsAttested shouldBe true
            calls shouldBe 3
        }
    }

    @Test
    fun `detail retry remains bounded and never retries contradictory evidence`() = runTest {
        val row = item("mal", "42", "Work")
        for ((mode, reason) in listOf(
            "unavailable" to MangaAllCatalogDetailRejection.DETAIL_UNAVAILABLE,
            "timeout" to MangaAllCatalogDetailRejection.DETAIL_TIMEOUT,
            "contradiction" to MangaAllCatalogDetailRejection.OWNER_MISMATCH,
        )) {
            var calls = 0
            val catalog = source(
                "mal",
                search = { CatalogPage(listOf(row), false) },
                detailResult = {
                    calls++
                    when (mode) {
                        "timeout" -> {
                            delay(20_000)
                            Result.success(row)
                        }
                        "contradiction" -> Result.success(row.copy(providerId = "43"))
                        else -> Result.failure(CatalogError.NetworkError(IOException("Unavailable")))
                    }
                },
            )
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute("Work")
            result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
            result.identity shouldBe null
            result.detailRejections shouldBe mapOf(reason to 1)
            calls shouldBe if (mode == "contradiction") 1 else 3
        }
    }

    @Test
    fun `detail access stops and rate limits are never retried`() = runTest {
        val cases = listOf(
            CatalogError.HttpError(403, "Forbidden") to MangaAllCatalogDetailRejection.ACCESS_STOP,
            CatalogError.RateLimitExceeded() to MangaAllCatalogDetailRejection.RATE_LIMITED,
            CatalogError.HttpError(404, "Not found") to MangaAllCatalogDetailRejection.HTTP_REJECTED,
        )
        for ((failure, expected) in cases) {
            var calls = 0
            val row = item("kitsu", "42", "Work")
            val catalog = source(
                "kitsu",
                search = { CatalogPage(listOf(row), false) },
                detailResult = {
                    calls++
                    Result.failure(failure)
                },
            )
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute("Work")
            result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
            result.detailRejections shouldBe mapOf(expected to 1)
            calls shouldBe 1
        }
    }

    @Test
    fun `Kitsu public credit access stops and transient failures are never retried`() = runTest {
        val cases = listOf(
            CatalogPublishedCreditStatus.ACCESS_STOP to MangaAllCatalogDetailRejection.ACCESS_STOP,
            CatalogPublishedCreditStatus.RATE_LIMITED to MangaAllCatalogDetailRejection.RATE_LIMITED,
            CatalogPublishedCreditStatus.TRANSIENT_FAILURE to MangaAllCatalogDetailRejection.DETAIL_UNAVAILABLE,
            CatalogPublishedCreditStatus.INCOMPLETE to MangaAllCatalogDetailRejection.DETAIL_UNAVAILABLE,
            CatalogPublishedCreditStatus.FAILED to MangaAllCatalogDetailRejection.DETAIL_UNAVAILABLE,
        )
        for ((creditStatus, expected) in cases) {
            var calls = 0
            val row = item(
                "kitsu",
                "42",
                "Work",
                authors = listOf("Author"),
                artists = listOf("Artist"),
                format = CatalogItemFormat.MANGA,
            ).copy(publishedCreditStatus = creditStatus)
            val catalog = source(
                "kitsu",
                search = { CatalogPage(listOf(row), false) },
                detailResult = {
                    calls++
                    Result.success(row)
                },
            )
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute(
                "Work",
                requiredCreatorNames = listOf("Author", "Artist"),
            )
            result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
            result.detailRejections shouldBe mapOf(expected to 1)
            calls shouldBe 1
        }
    }

    @Test
    fun `same owner detail candidates stop after HTTP or public credit refusal`() = runTest {
        val cases = listOf(
            Result.failure<CatalogItem>(CatalogError.HttpError(403, "Forbidden")) to
                MangaAllCatalogDetailRejection.ACCESS_STOP,
            Result.failure<CatalogItem>(CatalogError.RateLimitExceeded()) to
                MangaAllCatalogDetailRejection.RATE_LIMITED,
            Result.success(
                item("kitsu", "42", "Work").copy(
                    publishedCreditStatus = CatalogPublishedCreditStatus.ACCESS_STOP,
                ),
            ) to MangaAllCatalogDetailRejection.ACCESS_STOP,
            Result.success(
                item("kitsu", "42", "Work").copy(
                    publishedCreditStatus = CatalogPublishedCreditStatus.RATE_LIMITED,
                ),
            ) to MangaAllCatalogDetailRejection.RATE_LIMITED,
        )
        for ((response, reason) in cases) {
            val rows = listOf(item("kitsu", "42", "Work"), item("kitsu", "43", "Work"))
            val calls = mutableListOf<String>()
            val catalog = source(
                "kitsu",
                search = { CatalogPage(rows, false) },
                detailResult = { id ->
                    calls += id
                    delay(10)
                    response
                },
            )
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute(
                "Work",
                requiredCreatorNames = listOf("Author"),
            )
            result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
            result.identity shouldBe null
            result.candidateCount shouldBe 2
            result.detailRejections shouldBe mapOf(reason to 1)
            calls.size shouldBe 1
        }
    }

    @Test
    fun `a later same owner refusal invalidates earlier success without stopping independent owner`() = runTest {
        val rows = listOf(
            item("kitsu", "42", "Work"),
            item("kitsu", "43", "Work"),
            item("kitsu", "44", "Work"),
        )
        val calls = mutableListOf<String>()
        val kitsu = source(
            "kitsu",
            search = { CatalogPage(rows, false) },
            detailResult = { id ->
                calls += id
                if (calls.size == 1) {
                    Result.success(withVerifiedKitsuCredits(item("kitsu", id, "Work", authors = listOf("Author"))))
                } else {
                    Result.failure(CatalogError.HttpError(403, "Forbidden"))
                }
            },
        )
        var independentCalls = 0
        val mal = source(
            "mal",
            search = { CatalogPage(listOf(item("mal", "71", "Work")), false) },
            detailResult = { id ->
                independentCalls++
                Result.success(item("mal", id, "Work", authors = listOf("Other Author")))
            },
        )
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(kitsu, mal)).execute(
            "Work",
            requiredCreatorNames = listOf("Author"),
        )
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        result.identity shouldBe null
        result.candidateCount shouldBe 4
        result.detailRejections shouldBe mapOf(MangaAllCatalogDetailRejection.ACCESS_STOP to 1)
        calls.size shouldBe 2
        independentCalls shouldBe 1
    }

    @Test
    fun `optional Kitsu credits do not erase a provider refusal`() = runTest {
        val row = item("kitsu", "42", "Work")
        val detail = row.copy(publishedCreditStatus = CatalogPublishedCreditStatus.ACCESS_STOP)
        val result = ResolveMangaAllIndependentCatalogIdentity(
            registry(source("kitsu", search = { CatalogPage(listOf(row), false) }, detail = { detail })),
        ).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        result.detailRejections shouldBe mapOf(MangaAllCatalogDetailRejection.ACCESS_STOP to 1)
        result.identity shouldBe null
    }

    @Test
    fun `Kitsu base staff cannot satisfy creators without exact public credit record`() = runTest {
        val incomplete = item(
            "kitsu",
            "42",
            "Work",
            authors = listOf("Author"),
            artists = listOf("Artist"),
            format = CatalogItemFormat.MANGA,
        ).copy(publishedCreditStatus = CatalogPublishedCreditStatus.INCOMPLETE)
        val incompleteResult = ResolveMangaAllIndependentCatalogIdentity(
            registry(source("kitsu", search = { CatalogPage(listOf(incomplete), false) }, detail = { incomplete })),
        ).execute("Work", requiredCreatorNames = listOf("Author", "Artist"))
        incompleteResult.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        incompleteResult.detailRejections shouldBe mapOf(
            MangaAllCatalogDetailRejection.DETAIL_UNAVAILABLE to 1,
        )

        val verifiedCredits = CatalogPublishedCreditRecord(
            provider = "kitsu",
            workExternalId = "42",
            credits = listOf(
                CatalogPublishedCredit("Story", "Author"),
                CatalogPublishedCredit("Art", "Artist"),
            ),
        )
        val verified = incomplete.copy(
            publishedCreditRecord = verifiedCredits,
            publishedCreditStatus = CatalogPublishedCreditStatus.VERIFIED,
        )
        val verifiedResult = ResolveMangaAllIndependentCatalogIdentity(
            registry(source("kitsu", search = { CatalogPage(listOf(verified), false) }, detail = { verified })),
        ).execute("Work", requiredCreatorNames = listOf("Author", "Artist"))
        verifiedResult.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        verifiedResult.identity?.providerId shouldBe "42"
    }

    @Test
    fun `detail cancellation never enters retry loop`() = runTest {
        val row = item("mal", "42", "Work")
        var calls = 0
        val catalog = source(
            "mal",
            search = { CatalogPage(listOf(row), false) },
            detailResult = {
                calls++
                Result.failure(CancellationException("cancelled"))
            },
        )
        shouldThrow<CancellationException> {
            ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute("Work")
        }
        calls shouldBe 1
    }

    @Test
    fun `catalog published alias must also be corroborated by the owning detail`() = runTest {
        val searchItem = item("shikimori", "42", "Primary")
            .copy(titles = mapOf("alternate" to "Requested Alias"))
        val verified = source("shikimori", search = {
            CatalogPage(listOf(searchItem), false)
        }, detail = { searchItem.copy(authors = listOf("Verified Creator")) })
        val unverified = source("shikimori", search = {
            CatalogPage(listOf(searchItem), false)
        }, detail = { searchItem.copy(titles = emptyMap()) })

        ResolveMangaAllIndependentCatalogIdentity(registry(verified))
            .execute("Requested Alias").status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
        ResolveMangaAllIndependentCatalogIdentity(registry(unverified))
            .execute("Requested Alias").status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
    }

    @Test
    fun `no exact title or supplied alias match is not found when all catalogs complete`() = runTest {
        val mal = source("mal", search = {
            CatalogPage(listOf(item("mal", "42", "Different Work")), false)
        })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_NOT_FOUND
        result.identity shouldBe null
    }

    @Test
    fun `cancelled lookup propagates rather than becoming a false empty catalog`() = runTest {
        val mal = source("mal", searchResult = { throw CancellationException("cancelled") })
        shouldThrow<CancellationException> {
            ResolveMangaAllIndependentCatalogIdentity(registry(mal)).execute("Work")
        }
    }

    @Test
    fun `all four independent catalog adapters share the same closed identity and creator contract`() = runTest {
        for (provider in listOf("mangaupdates", "shikimori", "mal", "kitsu")) {
            val first = item(provider, "42", "Work").copy(format = CatalogItemFormat.MANGA)
            val second = first.copy(providerId = "43")
            val positive = source(provider, search = {
                CatalogPage(listOf(first, second), false, totalCount = 2)
            }, detail = { id ->
                withVerifiedKitsuCredits(
                    first.copy(providerId = id, authors = listOf(if (id == "42") "Creator A" else "Creator B")),
                )
            })
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(positive))
                .execute("Work", CatalogItemFormat.MANGA, requiredCreatorNames = listOf("Creator A"))
            result.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
            result.identity?.provider shouldBe provider
            result.identity?.providerId shouldBe "42"
            result.creatorsAttested shouldBe true

            val missing = source(provider, search = {
                CatalogPage(listOf(first, second), false, totalCount = 2)
            }, detail = { id ->
                withVerifiedKitsuCredits(
                    first.copy(providerId = id, authors = if (id == "42") listOf("Creator A") else emptyList()),
                )
            })
            val missingResult = ResolveMangaAllIndependentCatalogIdentity(registry(missing))
                .execute("Work", CatalogItemFormat.MANGA, requiredCreatorNames = listOf("Creator A"))
            if (provider == "kitsu") {
                missingResult.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
                missingResult.detailRejections shouldBe mapOf(
                    MangaAllCatalogDetailRejection.DETAIL_UNAVAILABLE to 1,
                )
            } else {
                missingResult.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_AMBIGUOUS
            }

            val truncated = source(provider, search = {
                CatalogPage(listOf(first), false, totalCount = 2)
            }, detail = { error("Incomplete catalog cannot authorize details") })
            ResolveMangaAllIndependentCatalogIdentity(registry(truncated))
                .execute("Work", CatalogItemFormat.MANGA).status shouldBe
                MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE

            val wrong = source(provider, search = {
                CatalogPage(listOf(first), false, totalCount = 1)
            }, detail = { withVerifiedKitsuCredits(first.copy(providerId = "99")) })
            ResolveMangaAllIndependentCatalogIdentity(registry(wrong))
                .execute("Work", CatalogItemFormat.MANGA).status shouldBe
                MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        }
    }

    @Test
    fun `native retrieval hints require independently published titles on all four catalogs`() = runTest {
        for (provider in listOf("mangaupdates", "shikimori", "mal", "kitsu")) {
            val native = "作品"
            val row = item(provider, "42", "Work").copy(format = CatalogItemFormat.MANGA)
            val detail = row.copy(titles = mapOf("native" to native), authors = listOf("Creator"))
            val verified = source(provider, search = { query ->
                query.query shouldBe native
                CatalogPage(listOf(row), false)
            }, detail = { detail })
            val missing = source(provider, search = {
                CatalogPage(listOf(row), false)
            }, detail = { row })
            val unrelated = source(provider, search = {
                CatalogPage(listOf(row.copy(title = native)), false)
            }, detail = { error("Retrieval hint cannot supply the frozen identity") })
            val positive = ResolveMangaAllIndependentCatalogIdentity(registry(verified))
                .execute("Work", CatalogItemFormat.MANGA, searchTitle = native)
            positive.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
            ResolveMangaAllIndependentCatalogIdentity(registry(missing))
                .execute("Work", CatalogItemFormat.MANGA, searchTitle = native).status shouldBe
                MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
            ResolveMangaAllIndependentCatalogIdentity(registry(unrelated))
                .execute("Work", CatalogItemFormat.MANGA, searchTitle = native).status shouldBe
                MangaAllCatalogIdentityStatus.CATALOG_NOT_FOUND
        }
    }

    @Test
    fun `reviewed creator aliases preserve two distinct required credits for every catalog`() = runTest {
        for (provider in listOf("mangaupdates", "shikimori", "mal", "kitsu")) {
            val row = item(provider, "42", "Work").copy(format = CatalogItemFormat.MANGA)
            val required = listOf("Writer", "Artist")
            val aliases = mapOf("Artist" to listOf("Alternate Artist"))
            fun catalog(names: List<String>) = source(provider, search = {
                CatalogPage(listOf(row), false)
            }, detail = { withVerifiedKitsuCredits(row.copy(authors = names)) })
            val positive = ResolveMangaAllIndependentCatalogIdentity(
                registry(catalog(listOf("Writer", "Alternate Artist"))),
            ).execute(
                "Work",
                CatalogItemFormat.MANGA,
                requiredCreatorNames = required,
                requiredCreatorAliases = aliases,
            )
            positive.status shouldBe MangaAllCatalogIdentityStatus.RESOLVED
            val missing = ResolveMangaAllIndependentCatalogIdentity(
                registry(catalog(listOf("Alternate Artist"))),
            ).execute(
                "Work",
                CatalogItemFormat.MANGA,
                requiredCreatorNames = required,
                requiredCreatorAliases = aliases,
            )
            missing.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNVERIFIED
        }
        shouldThrow<IllegalArgumentException> {
            mangaAllCatalogCreatorGroups(listOf("Writer", "Artist"), mapOf("Artist" to listOf("Writer")))
        }
    }

    @Test
    fun `search access stops and rate limits are never retried`() = runTest {
        val cases = listOf(
            CatalogError.HttpError(403, "Forbidden") to MangaAllCatalogSearchFailure.ACCESS_STOP,
            CatalogError.RateLimitExceeded() to MangaAllCatalogSearchFailure.RATE_LIMITED,
            CatalogError.HttpError(404, "Not found") to MangaAllCatalogSearchFailure.HTTP_REJECTED,
        )
        for ((failure, expected) in cases) {
            var calls = 0
            val catalog = source("kitsu", searchResult = {
                calls++
                Result.failure(failure)
            })
            val result = ResolveMangaAllIndependentCatalogIdentity(registry(catalog)).execute("Work")
            result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNAVAILABLE
            result.searchFailures shouldBe mapOf(expected to 1)
            calls shouldBe 1
        }
    }

    @Test
    fun `catalog search failures preserve closed reasons without authorizing identity`() = runTest {
        val timeout = source("mal", searchResult = {
            delay(30_000)
            Result.success(CatalogPage(emptyList(), false))
        })
        val failed = source("kitsu", searchResult = {
            Result.failure(IllegalStateException("unavailable"))
        })
        val invalid = source("shikimori", search = {
            CatalogPage(listOf(item("mal", "42", "Work")), false)
        })
        val result = ResolveMangaAllIndependentCatalogIdentity(registry(timeout, failed, invalid)).execute("Work")
        result.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_UNAVAILABLE
        result.identity shouldBe null
        result.catalogsFailed shouldBe 3
        result.searchFailures shouldBe mapOf(
            MangaAllCatalogSearchFailure.TIMEOUT to 1,
            MangaAllCatalogSearchFailure.REQUEST_FAILED to 1,
            MangaAllCatalogSearchFailure.INVALID_RESPONSE to 1,
        )
        val available = source("mangaupdates", search = {
            CatalogPage(listOf(item("mangaupdates", "42", "Work")), false)
        }, detail = { error("Partial search cannot authorize identity") })
        val partial = ResolveMangaAllIndependentCatalogIdentity(registry(available, invalid)).execute("Work")
        partial.status shouldBe MangaAllCatalogIdentityStatus.CATALOG_INCOMPLETE
        partial.identity shouldBe null
        partial.searchFailures shouldBe mapOf(MangaAllCatalogSearchFailure.INVALID_RESPONSE to 1)
    }

    private fun item(
        provider: String,
        id: String,
        title: String,
        authors: List<String> = emptyList(),
        artists: List<String> = emptyList(),
        externalIds: Map<String, String> = emptyMap(),
        format: CatalogItemFormat = CatalogItemFormat.UNKNOWN,
    ) = CatalogItem(
        provider = provider,
        providerId = id,
        title = title,
        format = format,
        authors = authors,
        artists = artists,
        externalIds = externalIds,
    )

    private fun withVerifiedKitsuCredits(item: CatalogItem): CatalogItem {
        if (item.provider != "kitsu") return item
        val credits = buildList {
            item.authors.forEach { add(CatalogPublishedCredit(role = "Story", name = it)) }
            item.artists.forEach { add(CatalogPublishedCredit(role = "Art", name = it)) }
        }
        return item.copy(
            publishedCreditRecord = credits.takeIf { it.isNotEmpty() }?.let {
                CatalogPublishedCreditRecord(
                    provider = "kitsu",
                    workExternalId = item.providerId,
                    credits = it,
                )
            },
            publishedCreditStatus = if (credits.isNotEmpty()) {
                CatalogPublishedCreditStatus.VERIFIED
            } else {
                CatalogPublishedCreditStatus.INCOMPLETE
            },
        )
    }

    private fun source(
        id: String,
        search: (CatalogQuery) -> CatalogPage = { CatalogPage(emptyList(), false) },
        detail: (String) -> CatalogItem = { item(id, it, "Work") },
        searchResult: (suspend (CatalogQuery) -> Result<CatalogPage>)? = null,
        detailResult: (suspend (String) -> Result<CatalogItem>)? = null,
    ) = object : SearchProvider, MetadataProvider {
        override val integrationId = IntegrationId(id)
        override suspend fun search(query: CatalogQuery): Result<CatalogPage> =
            searchResult?.invoke(query) ?: Result.success(search(query))
        override suspend fun getDetails(externalId: String): Result<CatalogItem> =
            detailResult?.invoke(externalId) ?: Result.success(detail(externalId))
    }

    private fun registry(vararg sources: SearchProvider) = object : IntegrationRegistry {
        override fun searchProviders(): List<SearchProvider> = sources.toList()
        override fun metadataProviders(): List<MetadataProvider> = sources.filterIsInstance<MetadataProvider>()
        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = emptyList()
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }
}
