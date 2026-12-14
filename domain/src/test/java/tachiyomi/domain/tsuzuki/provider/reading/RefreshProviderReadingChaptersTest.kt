package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.provider.ProviderId

class RefreshProviderReadingChaptersTest {

    private val providerId = ProviderId("org.example.reader")
    private val binding = ProviderReadingBinding(
        id = "binding-1",
        canonicalTitleId = "title-1",
        ref = ProviderBindingRef(
            providerId = providerId,
            facetId = "en",
            externalWorkId = "work-1",
        ),
        verification = ProviderBindingVerification.EXACT,
        availability = ProviderBindingAvailability.AVAILABLE,
        createdAt = 1,
        updatedAt = 1,
    )

    @Test
    fun `publishes one complete provider snapshot only after final chapter page`() = runBlocking {
        val cursors = mutableListOf<String?>()
        var published: List<ChapterEvidence>? = null
        val gateway = gateway { request ->
            cursors += request.cursor?.value
            when (request.cursor?.value) {
                null -> ProviderCallResult.Success(
                    ProviderPage(
                        items = listOf(
                            ProviderChapterObservation("c1", "Chapter 1", rawNumber = 1.0),
                            ProviderChapterObservation("c2", "Chapter 2", rawNumber = 2.0),
                        ),
                        nextCursor = ProviderCursor("next"),
                    ),
                )
                "next" -> ProviderCallResult.Success(
                    ProviderPage(
                        items = listOf(
                            ProviderChapterObservation("c3", "Chapter 3", rawNumber = 3.0),
                        ),
                        nextCursor = null,
                    ),
                )
                else -> error("unexpected cursor")
            }
        }
        var publishedProducerId: String? = null
        var publishedSnapshotObservedAt: Long? = null
        val interactor = RefreshProviderReadingChapters(
            gateway = gateway,
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = { titleId, producerId, snapshotObservedAt, evidence ->
                titleId shouldBe "title-1"
                publishedProducerId = producerId
                publishedSnapshotObservedAt = snapshotObservedAt
                published = evidence
            },
            clock = { 42L },
        )

        interactor.execute(binding) shouldBe ProviderCallResult.Success(3)
        cursors shouldBe listOf(null, "next")
        publishedProducerId shouldBe binding.ref.evidenceProducerId()
        publishedSnapshotObservedAt shouldBe 42L
        published!!.map { it.externalChapterKey } shouldBe listOf("c1", "c2", "c3")
        published!!.map { it.observedAt }.distinct() shouldBe listOf(42L)
    }

    @Test
    fun `shadow source collection validates every page without publishing a canonical snapshot`() = runBlocking {
        val observed = mutableListOf<String>()
        val cursors = mutableListOf<String?>()
        val interactor = RefreshProviderReadingChapters(
            gateway = gateway { request ->
                cursors += request.cursor?.value
                when (request.cursor?.value) {
                    null -> ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("c100", "Chapter 100")),
                            nextCursor = ProviderCursor("next"),
                        ),
                    )
                    "next" -> ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("c101", "Chapter 101")),
                            nextCursor = null,
                        ),
                    )
                    else -> error("unexpected cursor")
                }
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            // The same validated pages can feed provisional evidence, but must
            // not materialize or publish a second authoritative snapshot.
            publishSnapshot = null,
            clock = { 42L },
            onPageCollected = { page, observedAt ->
                observedAt shouldBe 42L
                observed += page.map(ProviderChapterObservation::providerChapterId)
            },
        )

        interactor.execute(binding) shouldBe ProviderCallResult.Success(2)
        cursors shouldBe listOf(null, "next")
        observed shouldBe listOf("c100", "c101")
    }

    @Test
    fun `later page failure never publishes a partial canonical inventory`() = runBlocking {
        var published = false
        val attemptedPages = mutableListOf<String>()
        var calls = 0
        val interactor = RefreshProviderReadingChapters(
            gateway = gateway { request ->
                calls += 1
                if (request.cursor == null) {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation("c1", "Chapter 1")),
                            nextCursor = ProviderCursor("next"),
                        ),
                    )
                } else {
                    ProviderCallResult.Failure(
                        ProviderError(ProviderErrorCode.TIMEOUT, retryable = true),
                    )
                }
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = { _, _, _, _ -> published = true },
            clock = { 1L },
            onPageStarted = { page -> attemptedPages += "started:$page" },
            onPageFinished = { page, itemCount, error, elapsed ->
                (elapsed >= 0L) shouldBe true
                attemptedPages += "finished:$page:${itemCount ?: "none"}:${error?.name ?: "OK"}"
            },
        )

        interactor.execute(binding) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.TIMEOUT, retryable = true),
        )
        calls shouldBe 2
        attemptedPages shouldBe listOf(
            "started:1",
            "finished:1:1:OK",
            "started:2",
            "finished:2:none:TIMEOUT",
        )
        published shouldBe false
    }

    @Test
    fun `repeated cursor or chapter identity fails closed without reconciliation`() = runBlocking {
        var published = false
        val looping = RefreshProviderReadingChapters(
            gateway = gateway {
                ProviderCallResult.Success(
                    ProviderPage(
                        items = listOf(ProviderChapterObservation("c1", "Chapter 1")),
                        nextCursor = ProviderCursor("same"),
                    ),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = { _, _, _, _ -> published = true },
            clock = { 1L },
        )

        looping.execute(binding) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.MALFORMED_RESULT, retryable = false),
        )
        published shouldBe false

        var page = 0
        val duplicate = RefreshProviderReadingChapters(
            gateway = gateway {
                page += 1
                ProviderCallResult.Success(
                    ProviderPage(
                        items = listOf(ProviderChapterObservation("duplicate", "Chapter $page")),
                        nextCursor = if (page == 1) ProviderCursor("next") else null,
                    ),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = { _, _, _, _ -> published = true },
            clock = { 1L },
        )

        duplicate.execute(binding) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.MALFORMED_RESULT, retryable = false),
        )
        published shouldBe false
    }

    @Test
    fun `complete empty provider inventory still publishes a snapshot to detach stale support`() = runBlocking {
        var published = false
        val interactor = RefreshProviderReadingChapters(
            gateway = gateway {
                ProviderCallResult.Success(
                    ProviderPage(
                        items = emptyList(),
                        nextCursor = null,
                    ),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = { titleId, producerId, snapshotObservedAt, evidence ->
                titleId shouldBe "title-1"
                producerId shouldBe binding.ref.evidenceProducerId()
                snapshotObservedAt shouldBe 77L
                evidence shouldBe emptyList()
                published = true
            },
            clock = { 77L },
        )

        interactor.execute(binding) shouldBe ProviderCallResult.Success(0)
        published shouldBe true
    }

    @Test
    fun `unavailable binding never invokes Provider runtime`() = runBlocking {
        var invoked = false
        val interactor = RefreshProviderReadingChapters(
            gateway = gateway {
                invoked = true
                error("must not invoke")
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = { _, _, _, _ -> error("must not publish") },
            clock = { 1L },
        )

        interactor.execute(
            binding.copy(availability = ProviderBindingAvailability.UNAVAILABLE),
        ) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.UNAVAILABLE, retryable = false),
        )
        invoked shouldBe false
    }

    @Test
    fun `successful pages report safe progress before a later page fails without publishing inventory`() = runBlocking {
        val pageProgress = mutableListOf<Pair<Int, Int>>()
        var published = false
        val refresher = RefreshProviderReadingChapters(
            gateway = gateway { request ->
                if (request.cursor == null) {
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation("c1", "Chapter 1", rawNumber = 1.0),
                                ProviderChapterObservation("c2", "Chapter 2", rawNumber = 2.0),
                            ),
                            nextCursor = ProviderCursor("second"),
                        ),
                    )
                } else {
                    ProviderCallResult.Failure(
                        ProviderError(ProviderErrorCode.NETWORK_ERROR, retryable = true),
                    )
                }
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = { _, _, _, _ -> published = true },
            clock = { 42L },
            onPageObserved = { pages, observations -> pageProgress += pages to observations },
        )

        refresher.execute(binding) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.NETWORK_ERROR, retryable = true),
        )
        pageProgress shouldBe listOf(1 to 2)
        published shouldBe false
    }

    @Test
    fun `provisional source resumes at a persisted page cursor without publishing a snapshot`() = runBlocking {
        val requested = mutableListOf<String?>()
        val accepted = mutableListOf<String?>()
        val refresher = RefreshProviderReadingChapters(
            gateway = gateway { request ->
                requested += request.cursor?.value
                ProviderCallResult.Success(
                    ProviderPage(
                        items = listOf(ProviderChapterObservation("c33", "Chapter 33")),
                        nextCursor = null,
                    ),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
            clock = { 42L },
            onPageAccepted = { next -> accepted += next?.value },
        )

        refresher.execute(binding, startingCursor = ProviderCursor("page-33")) shouldBe
            ProviderCallResult.Success(1)
        requested shouldBe listOf("page-33")
        accepted shouldBe listOf(null)
    }

    @Test
    fun `provisional page-limit returns incomplete progress rather than throwing away validated pages`() = runBlocking {
        val accepted = mutableListOf<String?>()
        var calls = 0
        val refresher = RefreshProviderReadingChapters(
            gateway = gateway { _ ->
                calls++
                ProviderCallResult.Success(
                    ProviderPage(
                        items = listOf(ProviderChapterObservation("chapter-$calls", "Chapter $calls")),
                        nextCursor = ProviderCursor("cursor-$calls"),
                    ),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
            clock = { 42L },
            onPageAccepted = { next -> accepted += next?.value },
        )

        refresher.execute(binding, allowPartialPageLimit = true) shouldBe ProviderCallResult.Success(32)
        calls shouldBe 32
        accepted.last() shouldBe "cursor-32"
    }

    @Test
    fun `native page cap expands only for authorized code11 snapshots`() = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val nativeBinding = binding.copy(
            ref = ProviderBindingRef(mangaAll, "en", "mangadot:317"),
        )
        for ((version, grant) in listOf(11L to true, 11L to false, 10L to true)) {
            var calls = 0
            var published = emptyList<ChapterEvidence>()
            val refresher = RefreshProviderReadingChapters(
                gateway = gateway(expectedProviderId = mangaAll, nativeGrant = grant) {
                    calls++
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(
                                ProviderChapterObservation(
                                    "mangadot:uploads:$calls",
                                    "Chapter $calls",
                                    language = "en",
                                ),
                            ),
                            nextCursor = if (calls == 33) null else ProviderCursor("page-$calls"),
                        ),
                    )
                },
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                publishSnapshot = { _, _, _, evidence -> published = evidence },
            )

            val result = refresher.execute(
                nativeBinding,
                allowPartialPageLimit = true,
                nativeSnapshotVersionCode = version,
            )
            val authorized = version == 11L && grant
            result shouldBe ProviderCallResult.Success(if (authorized) 33 else 32)
            calls shouldBe (if (authorized) 33 else 32)
            published.size shouldBe (if (authorized) 33 else 0)
        }
    }

    @Test
    fun `native inventory rejects invalid pages before advancing evidence or cursor`() = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val nativeBinding = binding.copy(ref = ProviderBindingRef(mangaAll, "en", "mangadot:317"))
        val valid = ProviderChapterObservation("mangadot:uploads:1", "Chapter 1", 1.0, language = "en")
        val next = ProviderCursor("m1:317:en:0123456789abcdef:1")
        val invalidPages = listOf(
            ProviderPage(emptyList<ProviderChapterObservation>(), next),
            ProviderPage(listOf(valid.copy(language = "pt-br")), null),
            ProviderPage(listOf(valid.copy(providerChapterId = "mangafire:1")), null),
            ProviderPage(listOf(valid.copy(rawNumber = 1.0001)), null),
            ProviderPage(
                (1..257).map { valid.copy(providerChapterId = "mangadot:uploads:$it") },
                null,
            ),
        )
        for (invalid in invalidPages) {
            val finished = mutableListOf<ProviderErrorCode?>()
            var delivered = 0
            var advanced = 0
            val refresher = RefreshProviderReadingChapters(
                gateway = gateway(expectedProviderId = mangaAll, nativeGrant = true) {
                    ProviderCallResult.Success(invalid)
                },
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                publishSnapshot = { _, _, _, _ -> error("Invalid native page cannot publish a snapshot") },
                onPageFinished = { _, _, error, _ -> finished += error },
                onPageCollected = { _, _ -> delivered++ },
                onPageAccepted = { advanced++ },
            )
            refresher.execute(nativeBinding, nativeSnapshotVersionCode = 17L) shouldBe
                ProviderCallResult.Failure(ProviderError(ProviderErrorCode.MALFORMED_RESULT, false))
            finished shouldBe listOf(ProviderErrorCode.MALFORMED_RESULT)
            delivered shouldBe 0
            advanced shouldBe 0
        }
    }

    @Test
    fun `native continuation cannot switch generation facet work offset or cursor format`() = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val nativeBinding = binding.copy(ref = ProviderBindingRef(mangaAll, "en", "mangadot:317"))
        val next = ProviderCursor("m1:317:en:0123456789abcdef:1")
        val invalidCursors = listOf(
            "m1:317:en:fedcba9876543210:2",
            "m1:317:pt-br:0123456789abcdef:2",
            "m1:318:en:0123456789abcdef:2",
            "m1:317:en:0123456789abcdef:3",
            "opaque",
        )
        for (invalid in invalidCursors) {
            val accepted = mutableListOf<String?>()
            val refresher = RefreshProviderReadingChapters(
                gateway = gateway(expectedProviderId = mangaAll, nativeGrant = true) { request ->
                    val first = request.cursor == null
                    ProviderCallResult.Success(
                        ProviderPage(
                            listOf(
                                ProviderChapterObservation(
                                    "mangadot:uploads:${if (first) 1 else 2}",
                                    "Chapter",
                                    language = "en",
                                ),
                            ),
                            if (first) next else ProviderCursor(invalid),
                        ),
                    )
                },
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                publishSnapshot = { _, _, _, _ -> error("Invalid continuation cannot publish") },
                onPageAccepted = { accepted += it?.value },
            )
            refresher.execute(nativeBinding, nativeSnapshotVersionCode = 17L) shouldBe
                ProviderCallResult.Failure(ProviderError(ProviderErrorCode.MALFORMED_RESULT, false))
            accepted shouldBe listOf(next.value)
        }
    }

    @Test
    fun `native resumed cursor must match work facet and prior prefix length before requesting chapters`() = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val nativeBinding = binding.copy(ref = ProviderBindingRef(mangaAll, "en", "mangadot:317"))
        val invalidCursors = listOf(
            "m1:317:en:0123456789abcdef:2",
            "m1:318:en:0123456789abcdef:1",
            "m1:317:es:0123456789abcdef:1",
            "opaque",
        )
        for (invalid in invalidCursors) {
            val refresher = RefreshProviderReadingChapters(
                gateway = gateway(expectedProviderId = mangaAll, nativeGrant = true) {
                    error("Mismatched cursor must fail before transport")
                },
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                publishSnapshot = null,
            )
            refresher.execute(
                nativeBinding,
                startingCursor = ProviderCursor(invalid),
                nativeSnapshotVersionCode = 17L,
                completedPagesBeforeResume = 1,
                priorNativeChapterKeys = setOf("mangadot:uploads:1"),
            ) shouldBe ProviderCallResult.Failure(ProviderError(ProviderErrorCode.MALFORMED_RESULT, false))
        }
    }

    @Test
    fun `native cursor offset bounds even terminal pages without durable prefix`() = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val nativeBinding = binding.copy(ref = ProviderBindingRef(mangaAll, "en", "mangadot:317"))
        val row = ProviderChapterObservation("mangadot:uploads:16001", "Chapter", language = "en")
        val refresher = RefreshProviderReadingChapters(
            gateway = gateway(expectedProviderId = mangaAll, nativeGrant = true) {
                ProviderCallResult.Success(ProviderPage(listOf(row), null))
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
            onPageCollected = { _, _ -> error("Overflow must not deliver evidence") },
        )
        refresher.execute(
            nativeBinding,
            startingCursor = ProviderCursor("m1:317:en:0123456789abcdef:16000"),
            nativeSnapshotVersionCode = 17L,
        ) shouldBe ProviderCallResult.Failure(ProviderError(ProviderErrorCode.MALFORMED_RESULT, false))
    }

    @Test
    fun `native terminal empty page is valid and ordinary providers retain empty continuation behavior`() = runBlocking {
        val mangaAll = ProviderId("app.tsuzuki.mangaall")
        val nativeBinding = binding.copy(ref = ProviderBindingRef(mangaAll, "en", "mangadot:317"))
        val terminal = RefreshProviderReadingChapters(
            gateway = gateway(expectedProviderId = mangaAll, nativeGrant = true) {
                ProviderCallResult.Success(ProviderPage(emptyList(), null))
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
        )
        terminal.execute(nativeBinding, nativeSnapshotVersionCode = 17L) shouldBe ProviderCallResult.Success(0)

        val accepted = mutableListOf<String?>()
        val ordinary = RefreshProviderReadingChapters(
            gateway = gateway { request ->
                ProviderCallResult.Success(
                    ProviderPage(emptyList(), if (request.cursor == null) ProviderCursor("next") else null),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
            onPageAccepted = { accepted += it?.value },
        )
        ordinary.execute(binding) shouldBe ProviderCallResult.Success(0)
        accepted shouldBe listOf("next", null)
    }

    @Test
    fun `resumed scan never exceeds the cumulative checkpoint page budget`() = runBlocking {
        var calls = 0
        val accepted = mutableListOf<String?>()
        val refresher = RefreshProviderReadingChapters(
            gateway = gateway {
                calls++
                ProviderCallResult.Success(
                    ProviderPage(
                        items = listOf(ProviderChapterObservation("chapter-$calls", "Chapter $calls")),
                        nextCursor = ProviderCursor("page-$calls"),
                    ),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
            onPageAccepted = { accepted += it?.value },
        )
        refresher.execute(
            binding,
            startingCursor = ProviderCursor("old"),
            allowPartialPageLimit = true,
            completedPagesBeforeResume = MAX_PROVISIONAL_CURSOR_PAGES - 1,
        ) shouldBe ProviderCallResult.Success(1)
        calls shouldBe 1
        accepted shouldBe listOf("page-1")
    }

    @Test
    fun `provisional MangaAll source scans 4341 unique chapters without a complete snapshot`() = runBlocking {
        val pageSizes = List(16) { 256 } + 245
        val accepted = mutableListOf<String?>()
        val counts = mutableListOf<Pair<Int, Int>>()
        val deliveredIds = hashSetOf<String>()
        val refresher = RefreshProviderReadingChapters(
            gateway = gateway { request ->
                val pageIndex = request.cursor?.value?.removePrefix("page-")?.toInt() ?: 0
                val items = (0 until pageSizes[pageIndex]).map { itemIndex ->
                    val number = pageIndex * 256 + itemIndex + 1
                    ProviderChapterObservation("mangadot-$number", "Chapter $number")
                }
                ProviderCallResult.Success(
                    ProviderPage(
                        items = items,
                        nextCursor = if (pageIndex + 1 < pageSizes.size) {
                            ProviderCursor("page-${pageIndex + 1}")
                        } else {
                            null
                        },
                    ),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
            clock = { 42L },
            onPageCollected = { page, observedAt ->
                observedAt shouldBe 42L
                page.forEach { deliveredIds.add(it.providerChapterId) shouldBe true }
            },
            onPageObserved = { pages, observations -> counts += pages to observations },
            onPageAccepted = { cursor -> accepted += cursor?.value },
        )

        refresher.execute(binding, allowPartialPageLimit = true) shouldBe ProviderCallResult.Success(4_341)
        counts.size shouldBe 17
        counts.last() shouldBe (17 to 4_341)
        deliveredIds.size shouldBe 4_341
        accepted.size shouldBe 17
        accepted.last() shouldBe null
    }

    @Test
    fun `provisional large scan enforces 16000 cap and never accepts an overflow page`() = runBlocking {
        suspend fun scan(lastPageCount: Int): Pair<ProviderCallResult<Int>, Pair<Int, Int>> {
            var delivered = 0
            var accepted = 0
            val refresher = RefreshProviderReadingChapters(
                gateway = gateway { request ->
                    val pageIndex = request.cursor?.value?.removePrefix("batch-")?.toInt() ?: 0
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = (0 until (if (pageIndex == 31) lastPageCount else 500)).map { index ->
                                ProviderChapterObservation("id-$pageIndex-$index", "Chapter $pageIndex-$index")
                            },
                            nextCursor = if (pageIndex == 31) null else ProviderCursor("batch-${pageIndex + 1}"),
                        ),
                    )
                },
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                publishSnapshot = null,
                onPageCollected = { page, _ -> delivered += page.size },
                onPageAccepted = { accepted++ },
            )
            return refresher.execute(binding, allowPartialPageLimit = true) to (delivered to accepted)
        }

        val atCap = scan(lastPageCount = 500)
        atCap.first shouldBe ProviderCallResult.Success(16_000)
        atCap.second shouldBe (16_000 to 32)

        val overflow = scan(lastPageCount = 501)
        overflow.first shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.RESOURCE_LIMIT, retryable = false),
        )
        // The invalid final page is not delivered or checkpointed.
        overflow.second shouldBe (15_500 to 31)
    }

    @Test
    fun `provisional source rejects duplicate IDs across pages without accepting invalid continuation`() = runBlocking {
        var acceptedPages = 0
        val deliveredPages = mutableListOf<List<String>>()
        val refresher = RefreshProviderReadingChapters(
            gateway = gateway { request ->
                ProviderCallResult.Success(
                    ProviderPage(
                        items = listOf(
                            ProviderChapterObservation(
                                "same-chapter",
                                if (request.cursor == null) "Chapter 1" else "Chapter 1 duplicate",
                            ),
                        ),
                        nextCursor = if (request.cursor == null) ProviderCursor("second") else null,
                    ),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
            onPageCollected = { page, _ ->
                deliveredPages += page.map(ProviderChapterObservation::providerChapterId)
            },
            onPageAccepted = { acceptedPages++ },
        )

        refresher.execute(binding, allowPartialPageLimit = true) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.MALFORMED_RESULT, retryable = false),
        )
        deliveredPages shouldBe listOf(listOf("same-chapter"))
        acceptedPages shouldBe 1
    }

    @Test
    fun `MangaDex UUID case variants cannot enter an inventory twice`() = runBlocking {
        val dexBinding = binding.copy(
            ref = ProviderBindingRef(
                ProviderId("app.tsuzuki.mangaall"),
                "en",
                "mangadex:11111111-2222-4333-8444-555555555555",
            ),
        )
        val id = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        val accepted = mutableListOf<String?>()
        val refresher = RefreshProviderReadingChapters(
            gateway = gateway(expectedProviderId = dexBinding.ref.providerId) { request ->
                ProviderCallResult.Success(
                    ProviderPage(
                        listOf(
                            ProviderChapterObservation(
                                "mangadex:" + if (request.cursor == null) id else id.uppercase(),
                                "Chapter 1",
                            ),
                        ),
                        nextCursor = if (request.cursor == null) ProviderCursor("second") else null,
                    ),
                )
            },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
            onPageAccepted = { accepted += it?.value },
        )
        refresher.execute(dexBinding) shouldBe ProviderCallResult.Failure(
            ProviderError(ProviderErrorCode.MALFORMED_RESULT, retryable = false),
        )
        accepted shouldBe listOf("second")
    }

    @Test
    fun `structural failures are reported as failed chapter attempts not successful HTTP pages`() = runBlocking {
        for (duplicateChapter in listOf(true, false)) {
            val finished = mutableListOf<Triple<Int, Int?, ProviderErrorCode?>>()
            val accepted = mutableListOf<String?>()
            var calls = 0
            val refresher = RefreshProviderReadingChapters(
                gateway = gateway {
                    calls++
                    val id = if (duplicateChapter) "same" else "chapter-$calls"
                    ProviderCallResult.Success(
                        ProviderPage(
                            items = listOf(ProviderChapterObservation(id, "Chapter $calls")),
                            nextCursor = ProviderCursor("repeated"),
                        ),
                    )
                },
                evidenceAdapter = ProviderChapterEvidenceAdapter(),
                publishSnapshot = null,
                onPageFinished = { page, count, error, _ -> finished += Triple(page, count, error) },
                onPageAccepted = { accepted += it?.value },
            )
            refresher.execute(binding, allowPartialPageLimit = true) shouldBe ProviderCallResult.Failure(
                ProviderError(ProviderErrorCode.MALFORMED_RESULT, retryable = false),
            )
            finished shouldBe listOf(Triple(1, 1, null), Triple(2, null, ProviderErrorCode.MALFORMED_RESULT))
            accepted shouldBe listOf("repeated")
        }
    }

    @Test
    fun `terminal empty inventory remains a successful zero-row chapter observation`() = runBlocking {
        val finished = mutableListOf<Triple<Int, Int?, ProviderErrorCode?>>()
        val refresher = RefreshProviderReadingChapters(
            gateway = gateway { ProviderCallResult.Success(ProviderPage(emptyList(), null)) },
            evidenceAdapter = ProviderChapterEvidenceAdapter(),
            publishSnapshot = null,
            onPageFinished = { page, count, error, _ -> finished += Triple(page, count, error) },
        )
        refresher.execute(binding) shouldBe ProviderCallResult.Success(0)
        finished shouldBe listOf(Triple(1, 0, null))
    }

    private fun gateway(
        expectedProviderId: ProviderId = providerId,
        nativeGrant: Boolean = false,
        chapters: suspend (
            ProviderReadingChaptersRequest,
        ) -> ProviderCallResult<ProviderPage<ProviderChapterObservation>>,
    ) = object : ProviderReadingGateway {
        override suspend fun supportsNativeChapterCoverage(
            binding: ProviderBindingRef,
            artifactVersionCode: Long,
        ): Boolean = nativeGrant

        override suspend fun lookup(
            providerId: ProviderId,
            request: ProviderReadingLookupRequest,
        ): ProviderCallResult<ProviderPage<ProviderWorkCandidate>> = error("not used")

        override suspend fun chapters(
            providerId: ProviderId,
            request: ProviderReadingChaptersRequest,
        ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
            providerId shouldBe expectedProviderId
            return chapters(request)
        }

        override suspend fun pages(
            providerId: ProviderId,
            request: ProviderReadingPagesRequest,
        ): ProviderCallResult<ProviderReadingDelivery> = error("not used")
    }
}
