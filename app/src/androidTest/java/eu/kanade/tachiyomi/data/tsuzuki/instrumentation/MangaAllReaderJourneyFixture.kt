package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.provider.reading.ActiveProviderScriptPackage
import eu.kanade.tachiyomi.provider.reading.ActiveProviderScriptPackageSource
import eu.kanade.tachiyomi.provider.reading.ScriptProviderReadingGateway
import eu.kanade.tachiyomi.provider.runtime.ProviderHostInvocationFactory
import eu.kanade.tachiyomi.provider.runtime.ProviderRuntimeClient
import eu.kanade.tachiyomi.ui.reader.CanonicalReaderTargetPlan
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.loader.ProviderHttpChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.ReaderChapterLoader
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import tachiyomi.core.provider.packageformat.ProviderPackageParser
import tachiyomi.data.Database
import tachiyomi.data.tsuzuki.CanonicalChapterRepositoryImpl
import tachiyomi.data.tsuzuki.chapter.ChapterEvidenceRepositoryImpl
import tachiyomi.data.tsuzuki.provider.ProviderReadingBindingRepositoryImpl
import tachiyomi.data.tsuzuki.provider.ProviderWorkSourceAssociationRepositoryImpl
import tachiyomi.domain.tsuzuki.chapter.evidence.ReconcileChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterLabel
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.provider.DefaultProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilities
import tachiyomi.domain.tsuzuki.provider.ProviderDescriptor
import tachiyomi.domain.tsuzuki.provider.ProviderFacetRef
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderNetworkPermission
import tachiyomi.domain.tsuzuki.provider.ProviderOrigin
import tachiyomi.domain.tsuzuki.provider.ProviderPermissionSet
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration
import tachiyomi.domain.tsuzuki.provider.ProviderRuntimeKind
import tachiyomi.domain.tsuzuki.provider.ProviderVersion
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingAvailability
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingVerification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterEvidenceAdapter
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingBinding
import tachiyomi.domain.tsuzuki.provider.reading.ProviderSourceEditionQualification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkSourceAssociation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkVerification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingChaptersRequest
import tachiyomi.domain.tsuzuki.provider.reading.RefreshProviderReadingChapters
import tachiyomi.domain.tsuzuki.provider.reading.ResolveProviderChapterReading
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Dedicated Android-test fixture for a SINGLE ReaderActivity session.
 * The production ReaderViewModel, Provider source resolver, isolated SCRIPT
 * runtime, chapter reconciler, HTTP page loader and viewer all execute normally.
 *
 * Only its injected Provider registry and package source are synthetic. No
 * repository enrolment, signature trust or production Provider is modified.
 */
internal data class MangaAllLiveReaderTarget(
    val workId: String,
    val chapterId: String?,
    val language: String,
    val chapterNumber: Int? = null,
    val volume: Int? = null,
) {
    init {
        require(Regex("(mangadex|mangadot|mangafire):[A-Za-z0-9._-]{1,128}").matches(workId))
        require(chapterId == null || Regex("[A-Za-z0-9._:-]{1,160}").matches(chapterId))
        require(chapterId != null || (chapterNumber != null && volume != null)) {
            "A live Reader target requires an exact chapter ID or a unique chapter number and volume"
        }
        require(chapterNumber == null || chapterNumber in 1..9999)
        require(volume == null || volume in 1..9999)
        require(Regex("[a-z]{2}(-[a-z]{2})?").matches(language))
    }
}

internal class MangaAllReaderJourneyFixture(
    private val context: Context,
    private val reader: ReaderActivity,
    private val database: Database,
    private val chapter: CanonicalChapter,
    private val originalCode7Package: Boolean = false,
    private val originalCode8Package: Boolean = false,
    private val originalCode9Package: Boolean = false,
    private val originalCode10Package: Boolean = false,
    private val liveTarget: MangaAllLiveReaderTarget? = null,
    private val syntheticMangaDot: Boolean = false,
    private val syntheticMangaDex: Boolean = false,
) : AutoCloseable {
    init {
        val originalPackageFlags = listOf(
            originalCode7Package,
            originalCode8Package,
            originalCode9Package,
            originalCode10Package,
        )
        require(originalPackageFlags.count { it } <= 1) {
            "Select at most one original MangaAll package"
        }
        require(!syntheticMangaDot || (liveTarget == null && originalPackageFlags.none { it })) {
            "Synthetic MangaDot must not alter an original Provider package"
        }
        require(!syntheticMangaDex || (liveTarget == null && originalPackageFlags.none { it } && !syntheticMangaDot)) {
            "Synthetic MangaDex must not alter an original Provider package or synthetic source"
        }
        require(liveTarget == null || originalCode8Package || originalCode9Package || originalCode10Package) {
            "Live Reader requires an original published package"
        }
    }
    private val providerId = ProviderId("app.tsuzuki.mangaall")
    private val workId = liveTarget?.workId ?: when {
        syntheticMangaDex -> "mangadex:11111111-2222-4333-8444-555555555555"
        syntheticMangaDot -> "mangadot:131"
        else -> "mangafire:zk12"
    }
    private var sourceChapterId = liveTarget?.chapterId ?: when {
        liveTarget != null -> "${liveTarget.workId.substringBefore(':')}:pending-chapter"
        originalCode7Package || originalCode8Package || originalCode9Package || originalCode10Package ->
            "mangafire:punpun-fixture-ch1"
        syntheticMangaDex -> "mangadex:aaaa1111-2222-4333-8444-555555555555"
        syntheticMangaDot -> "mangadot:chapters:13101"
        else -> "mangafire:chapter-one"
    }
    private val server = MockWebServer()
    private val failPageDelivery = AtomicBoolean(true)
    val pageDeliveryCalls = AtomicInteger()
    val imageRequests = AtomicInteger()
    private val runtimeCache = File(context.cacheDir, "mangaall-reader-journey")
    private val field = ReaderViewModel::class.java.getDeclaredField("resolveProviderChapterReading")
        .apply { isAccessible = true }
    private val pageClientField = ReaderViewModel::class.java.getDeclaredField("providerHttpLoaderFactory")
        .apply { isAccessible = true }
    private var originalResolver: Any? = null
    private var originalPageLoaderFactory: Any? = null
    private var swapped = false
    private var pageLoaderSwapped = false
    private val code7ImageUrl = "https://mfcdn.cc/replay/punpun/ch1.png"
    lateinit var selectedOption: ProviderChapterReadingOption
        private set

    init {
        val image = syntheticImage()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.url.encodedPath) {
                "/mangaall/chapters" -> MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(
                        """
                        {
                          "items":[{"providerChapterId":"$sourceChapterId","rawLabel":"Chapter 1",
                          "rawNumber":1.0,"language":"en"}],
                          "nextCursor":null
                        }
                        """.trimIndent(),
                    )
                    .build()
                "/mangaall/pages" -> {
                    pageDeliveryCalls.incrementAndGet()
                    if (failPageDelivery.get()) {
                        MockResponse.Builder().code(503).body("test failure").build()
                    } else {
                        MockResponse.Builder()
                            .code(200)
                            .addHeader("Content-Type", "application/json")
                            .body(
                                """
                                {"type":"page_list",
                                "pages":[{"url":"${server.url("/mangaall/image.png")}",
                                "headers":{}}]}
                                """.trimIndent(),
                            )
                            .build()
                    }
                }
                "/mangaall/image.png" -> {
                    imageRequests.incrementAndGet()
                    MockResponse.Builder().code(200)
                        .addHeader("Content-Type", "image/png")
                        .body(Buffer().write(image)).build()
                }
                else -> MockResponse.Builder().code(404).body("unmapped fixture route").build()
            }
        }
        server.start()
    }

    fun allowPages() {
        failPageDelivery.set(false)
    }

    /**
     * Reconcile a real provider SCRIPT chapter snapshot to the canonical
     * chapter already in the disposable Reader database, then replace only
     * the ReaderViewModel's provider resolver for this fixture.
     */
    suspend fun attach(): String? {
        val origin = origin()
        val liveSignedOrigins = liveTarget?.let {
            val signed = InstrumentationRegistry.getInstrumentation().context.assets
                .open(
                    if (originalCode10Package) {
                        "mangaall/code10-published-package.tsz"
                    } else if (originalCode9Package) {
                        "mangaall/code9-published-package.tsz"
                    } else {
                        "mangaall/code8-published-package.tsz"
                    },
                )
                .use { it.readBytes() }
            val parsed = ProviderPackageParser().parse(signed)
            requireNotNull(parsed.manifest.permissions.network).origins
        }
        val registration = ProviderRegistration(
            descriptor = ProviderDescriptor(
                id = providerId,
                name = "MangaAll (isolated test)",
                version = ProviderVersion(
                    when {
                        originalCode10Package -> "0.5.5"
                        originalCode9Package -> "0.5.4"
                        originalCode8Package -> "0.5.3"
                        else -> "0.5.2"
                    },
                    when {
                        originalCode10Package -> 10
                        originalCode9Package -> 9
                        originalCode8Package -> 8
                        else -> 7
                    },
                ),
                origin = ProviderOrigin.Repository("mangaall-android-fixture"),
                runtime = ProviderRuntimeKind.SCRIPT,
                capabilities = setOf(
                    ProviderCapabilities.ReadingLookupV1,
                    ProviderCapabilities.ReadingChaptersV1,
                    ProviderCapabilities.ReadingPagesV1,
                ),
                permissions = ProviderPermissionSet(
                    network = if (liveSignedOrigins != null) {
                        ProviderNetworkPermission(liveSignedOrigins, localNetwork = false)
                    } else if (originalCode7Package || originalCode8Package || originalCode9Package ||
                        originalCode10Package
                    ) {
                        ProviderNetworkPermission(
                            setOf(
                                "https://api.mangadex.org",
                                "https://mangadot.net",
                                "https://mangafire.to",
                                "https://mfcdn.cc",
                            ),
                            localNetwork = false,
                        )
                    } else {
                        ProviderNetworkPermission(setOf(origin), localNetwork = true)
                    },
                ),
                settings = emptyList(),
                contentLanguages = setOf(liveTarget?.language ?: "en"),
            ),
            lifecycleStatus = ProviderLifecycleStatus.ENABLED,
            facets = listOf(ProviderFacetRef(providerId, liveTarget?.language ?: "en")),
            configurationFingerprint = "android-journey",
        )
        val registry = DefaultProviderRegistry(registrations = { listOf(registration) })
        val script = """
            const origin = "$origin";
            const workId = "$workId";
            const chapterId = "$sourceChapterId";
            export default {
              reading: {
                lookup: async () => ({items:[],nextCursor:null}),
                chapters: async (request) => {
                  if (request.binding.externalWorkId !== workId) throw Error("wrong work");
                  return JSON.parse(await tsuzuki.http.get(origin + "/mangaall/chapters"));
                },
                pages: async (request) => {
                  if (request.binding.externalWorkId !== workId ||
                      request.providerChapterId !== chapterId ||
                      request.binding.facetId !== "en") throw Error("wrong exact source");
                  return JSON.parse(await tsuzuki.http.get(origin + "/mangaall/pages"));
                }
              }
            };
        """.trimIndent()
        val bytes = when {
            originalCode10Package -> InstrumentationRegistry.getInstrumentation().context.assets
                .open("mangaall/code10-published-package.tsz").use { it.readBytes() }
            originalCode9Package -> InstrumentationRegistry.getInstrumentation().context.assets
                .open("mangaall/code9-published-package.tsz").use { it.readBytes() }
            originalCode8Package -> InstrumentationRegistry.getInstrumentation().context.assets
                .open("mangaall/code8-published-package.tsz").use { it.readBytes() }
            originalCode7Package -> InstrumentationRegistry.getInstrumentation().context.assets
                .open("mangaall/code7-package.tsz").use { it.readBytes() }
            else -> syntheticPackage(origin, script)
        }
        val parsed = ProviderPackageParser().parse(bytes)
        if (originalCode8Package || originalCode9Package || originalCode10Package) {
            assertEquals("app.tsuzuki.mangaall", parsed.manifest.id)
            assertEquals(
                when {
                    originalCode10Package -> "0.5.5"
                    originalCode9Package -> "0.5.4"
                    else -> "0.5.3"
                },
                parsed.manifest.version.name,
            )
            assertEquals(
                when {
                    originalCode10Package -> 10L
                    originalCode9Package -> 9L
                    else -> 8L
                },
                parsed.manifest.version.code,
            )
            assertTrue(parsed.entries.containsKey("modules/router.js"))
            val originalSignedSha = when {
                originalCode10Package -> "bcdfd03ac18c3cfdd0517e08b58dde7efa1f5baa874e93002af28e518860f95f"
                originalCode9Package -> "d9c223146faa9fea0e5b1593711b74836bc0af3c2939b2c6f246dbb2e4646622"
                else -> null
            }
            if (originalSignedSha != null) {
                assertEquals(originalSignedSha, tachiyomi.core.provider.supplychain.sha256Hex(bytes))
            }
        }
        if (originalCode7Package) {
            assertEquals("app.tsuzuki.mangaall", parsed.manifest.id)
            assertEquals("0.5.2", parsed.manifest.version.name)
            assertEquals(7L, parsed.manifest.version.code)
            assertTrue(parsed.entries.containsKey("modules/router.js"))
            assertEquals("mangafire:zk12", workId)
            val replay = InstrumentationRegistry.getInstrumentation().context.assets
                .open("mangaall/code7-replay.json").bufferedReader()
                .use { JSONObject(it.readText()) }
            val punpun = replay.getJSONArray("cases").getJSONObject(0)
            assertEquals("punpun", punpun.getString("caseId"))
            assertEquals(workId, punpun.getString("sourceWorkId"))
            assertEquals(sourceChapterId, punpun.getString("sourceChapterId"))
            assertEquals(
                code7ImageUrl,
                punpun.getJSONObject("pages").getJSONArray("pages")
                    .getJSONObject(0).getString("url"),
            )
        }
        val gateway = ScriptProviderReadingGateway(
            registry = registry,
            packageSource = ActiveProviderScriptPackageSource {
                ActiveProviderScriptPackage(
                    repositoryId = "mangaall-android-fixture",
                    versionCode = parsed.manifest.version.code,
                    bytes = bytes,
                    parsed = parsed,
                )
            },
            runtimeClient = ProviderRuntimeClient(
                context = context,
                hostInvocationFactory = ProviderHostInvocationFactory(
                    context = context,
                    storageRoot = runtimeCache.apply { deleteRecursively() },
                    baseHttpClient = when {
                        liveTarget != null -> OkHttpClient.Builder()
                            .callTimeout(25, TimeUnit.SECONDS).build()
                        originalCode7Package || originalCode8Package ||
                            originalCode9Package || originalCode10Package -> packagedCode7HttpClient()
                        else -> OkHttpClient()
                    },
                ),
            ),
        )
        val binding = ProviderReadingBinding(
            id = "mangaall-journey-${chapter.id}",
            canonicalTitleId = chapter.canonicalTitleId,
            ref = ProviderBindingRef(providerId, liveTarget?.language ?: "en", workId),
            verification = ProviderBindingVerification.USER_CONFIRMED,
            availability = ProviderBindingAvailability.AVAILABLE,
            createdAt = 1,
            updatedAt = 1,
        )
        val canonicalRepository = CanonicalChapterRepositoryImpl(database)
        val evidenceRepository = ChapterEvidenceRepositoryImpl(database)
        val bindingRepository = ProviderReadingBindingRepositoryImpl(database)
        val workSourceAssociationRepository = ProviderWorkSourceAssociationRepositoryImpl(database)
        if (liveTarget == null) {
            bindingRepository.upsert(binding)
        } else {
            val association = ProviderWorkSourceAssociation(
                canonicalTitleId = chapter.canonicalTitleId,
                ref = binding.ref,
                workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
                editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
                observedAt = System.currentTimeMillis(),
            )
            assertTrue(
                "Live Reader fixture must persist the provisional author-corroborated work association",
                workSourceAssociationRepository.observe(association),
            )
            val persistedAssociation = workSourceAssociationRepository.get(binding.ref)
            assertEquals(ProviderWorkVerification.AUTHOR_CORROBORATED, persistedAssociation?.workVerification)
            assertEquals(ProviderSourceEditionQualification.UNRESOLVED, persistedAssociation?.editionQualification)
        }
        val reconciler = ReconcileChapterEvidence(
            parser = ParseCanonicalChapterLabel(),
            canonicalChapterRepository = canonicalRepository,
            evidenceRepository = evidenceRepository,
        )
        if (liveTarget != null) {
            // The test title is disposable: a source chapter observation cannot
            // attest a real catalog edition. Require chapter one and never
            // treat this bounded first page as a complete source inventory.
            val selectedChapters = mutableListOf<tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterObservation>()
            val seenCursors = hashSetOf<String>()
            var cursor: tachiyomi.domain.tsuzuki.provider.ProviderCursor? = null
            var inventoryComplete = false
            for (index in 0 until 12) {
                val observed = withTimeout(35_000L) {
                    gateway.chapters(
                        providerId,
                        ProviderReadingChaptersRequest(binding.ref, cursor = cursor),
                    )
                }
                if (observed !is ProviderCallResult.Success) return "CHAPTER_ATTESTATION_UNAVAILABLE"
                selectedChapters += observed.value.items.filter { observation ->
                    val idMatches = liveTarget.chapterId?.let { observation.providerChapterId == it } ?: true
                    val numberMatches = liveTarget.chapterNumber?.let {
                        observation.rawNumber == it.toDouble()
                    } ?: true
                    val volumeMatches = liveTarget.volume?.let { observation.volume == it } ?: true
                    idMatches && numberMatches && volumeMatches &&
                        (observation.language == null || observation.language == liveTarget.language)
                }
                val next = observed.value.nextCursor
                if (next == null) {
                    inventoryComplete = true
                    break
                }
                if (!seenCursors.add(next.toString())) return "CHAPTER_CURSOR_LIMIT"
                cursor = next
            }
            if (!inventoryComplete) return "CHAPTER_CURSOR_LIMIT"
            if (selectedChapters.isEmpty()) return "CHAPTER_NOT_ATTESTED_IN_BOUND"
            if (selectedChapters.size != 1) return "CHAPTER_AMBIGUOUS"
            val selected = selectedChapters.single()
            if (liveTarget.chapterId == null) {
                sourceChapterId = selected.providerChapterId
            }
            // A disposable canonical fixture must reflect the *actual*
            // source chapter number. Never remap a signed source chapter 336
            // onto synthetic chapter 1 merely to satisfy the Reader test.
            val expectedNumber = chapter.baseNumber?.toDouble()
            if (expectedNumber == null || selected.rawNumber != expectedNumber ||
                selected.volume != chapter.volume || selected.rawLabel.isBlank()
            ) {
                return "CHAPTER_IDENTITY_NOT_COMPATIBLE_WITH_TEST_FIXTURE"
            }
            val evidence = ProviderChapterEvidenceAdapter().toEvidence(
                canonicalTitleId = chapter.canonicalTitleId,
                binding = binding.ref,
                observations = listOf(selected),
            )
            reconciler.execute(chapter.canonicalTitleId, evidence)
        } else {
            val refresh = RefreshProviderReadingChapters(
                gateway = gateway,
                evidenceAdapter = ProviderChapterEvidenceAdapter(clock = { System.currentTimeMillis() }),
                reconcileChapterEvidence = reconciler,
            )
            val refreshed = refresh.execute(binding)
            assertTrue(
                "MangaAll SCRIPT chapter refresh must succeed: $refreshed",
                refreshed is ProviderCallResult.Success,
            )
            assertEquals(1, (refreshed as ProviderCallResult.Success).value)
        }
        val resolver = ResolveProviderChapterReading(
            canonicalChapterRepository = canonicalRepository,
            evidenceRepository = evidenceRepository,
            bindingRepository = bindingRepository,
            gateway = gateway,
            providerRegistry = registry,
            workSourceAssociationRepository = workSourceAssociationRepository,
        )
        val options = resolver.options(chapter.id)
        if (liveTarget != null && (options.size != 1 || options.single().providerChapterId != sourceChapterId)) {
            return "CHAPTER_MAPPING_UNRESOLVED"
        }
        assertEquals("Provider snapshot must reconcile to the exact canonical Reader chapter", 1, options.size)
        selectedOption = options.single()
        if (liveTarget != null) {
            assertTrue(
                "Live Reader must resolve through the provisional work-source association, not a user-confirmed binding",
                selectedOption.bindingId.startsWith("work-source:"),
            )
        }
        assertEquals(providerId, selectedOption.providerId)
        assertEquals(workId, selectedOption.externalWorkId)
        assertEquals(sourceChapterId, selectedOption.providerChapterId)
        if (originalCode7Package || originalCode8Package || originalCode9Package || originalCode10Package) {
            originalPageLoaderFactory = pageClientField.get(reader.viewModel)
            val images = if (liveTarget != null) {
                OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()
            } else {
                packagedCode7ImageClient()
            }
            val pageFactory: (CanonicalReaderTargetPlan.HttpPages) -> ReaderChapterLoader = { plan ->
                // The published Provider may list hundreds of pages. Only the
                // test's ephemeral loader is capped; original pages() output
                // and production Reader loading semantics remain unchanged.
                val bounded = if (liveTarget != null) plan.copy(pages = plan.pages.take(2)) else plan
                ProviderHttpChapterLoader.from(context, bounded, client = images)
            }
            pageClientField.set(reader.viewModel, pageFactory)
            pageLoaderSwapped = true
        }
        originalResolver = field.get(reader.viewModel)
        field.set(reader.viewModel, resolver)
        swapped = true
        return null
    }

    /**
     * No real network request leaves this test: neither this interceptor nor
     * the image interceptor ever calls proceed(). The production Host still
     * validates the unmodified .tsz origin allowlist for every request.
     */
    private fun packagedCode7HttpClient(): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val url = request.url
            assertEquals("GET", request.method)
            assertEquals("https", url.scheme)
            assertEquals("mangafire.to", url.host)
            val (status, response) = when (url.encodedPath) {
                "/api/titles/zk12/chapters" -> {
                    assertEquals("en", url.queryParameter("language"))
                    assertEquals("asc", url.queryParameter("order"))
                    assertEquals("1", url.queryParameter("page"))
                    200 to JSONObject()
                        .put(
                            "items",
                            JSONArray().put(
                                JSONObject().put("id", "punpun-fixture-ch1")
                                    .put("number", 1).put("name", "Chapter 1")
                                    .put("language", "en").put("type", "official")
                                    .put("createdAt", 1720000000),
                            ),
                        )
                        .put("meta", JSONObject().put("hasNext", false).put("lastPage", 1))
                        .toString()
                }
                "/api/chapters/punpun-fixture-ch1" -> {
                    pageDeliveryCalls.incrementAndGet()
                    if (failPageDelivery.get()) {
                        503 to "<html>synthetic failure</html>"
                    } else {
                        200 to JSONObject().put(
                            "data",
                            JSONObject().put("id", "punpun-fixture-ch1")
                                .put("mangaHid", "zk12").put("language", "en")
                                .put("pages", JSONArray().put(JSONObject().put("url", code7ImageUrl))),
                        ).toString()
                    }
                }
                else -> error("Unrecognized original-code7 HTTP route")
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Offline code7 fixture")
                .body(response.toResponseBody())
                .build()
        }.build()

    private fun packagedCode7ImageClient(): OkHttpClient {
        val image = syntheticImage()
        return OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("GET", request.method)
            assertEquals(code7ImageUrl, request.url.toString())
            assertEquals("https://mangafire.to", request.header("Referer"))
            imageRequests.incrementAndGet()
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("Synthetic PNG")
                .body(image.toResponseBody())
                .build()
        }.build()
    }

    private fun origin() = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }

    private fun syntheticPackage(origin: String, script: String): ByteArray {
        val manifest = """
            {
              "manifestVersion":1,
              "id":"app.tsuzuki.mangaall",
              "name":"MangaAll (isolated test)",
              "version":{"name":"0.5.2","code":7},
              "minHostApi":1,
              "entrypoint":"main.js",
              "capabilities":[
                {"id":"reading.lookup","version":1},
                {"id":"reading.chapters","version":1},
                {"id":"reading.pages","version":1}
              ],
              "permissions":{
                "network":{"origins":["$origin"],"localNetwork":true},
                "browser":{"origins":[]}
              },
              "contentLanguages":["en"],
              "settings":[]
            }
        """.trimIndent()
        return ByteArrayOutputStream().use { output ->
            ZipOutputStream(output).use { zip ->
                fun add(path: String, body: String) {
                    zip.putNextEntry(ZipEntry(path))
                    zip.write(body.encodeToByteArray())
                    zip.closeEntry()
                }
                add("manifest.json", manifest)
                add("main.js", script)
            }
            output.toByteArray()
        }
    }

    private fun syntheticImage(): ByteArray {
        val bitmap = Bitmap.createBitmap(512, 768, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(12, 168, 82))
        return try {
            ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }

    override fun close() {
        if (pageLoaderSwapped) {
            pageClientField.set(reader.viewModel, originalPageLoaderFactory)
            pageLoaderSwapped = false
        }
        if (swapped) {
            field.set(reader.viewModel, originalResolver)
            swapped = false
        }
        server.close()
        runtimeCache.deleteRecursively()
    }
}
