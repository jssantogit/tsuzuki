package eu.kanade.tachiyomi.provider.reading

import eu.kanade.tachiyomi.provider.runtime.ProviderHostInvocationPolicy
import eu.kanade.tachiyomi.provider.runtime.decodeMangaAllRouterDiagnostic
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import tachiyomi.core.provider.packageformat.ParsedProviderPackage
import tachiyomi.core.provider.packageformat.ProviderManifestCapability
import tachiyomi.core.provider.packageformat.ProviderManifestMangaAllChapterSnapshotPermission
import tachiyomi.core.provider.packageformat.ProviderManifestNetworkPermission
import tachiyomi.core.provider.packageformat.ProviderManifestPermissions
import tachiyomi.core.provider.packageformat.ProviderManifestVersion
import tachiyomi.core.provider.packageformat.ProviderScriptManifest
import tachiyomi.core.provider.runtime.ProviderHostModule
import tachiyomi.core.provider.runtime.ProviderRuntimeFailureCode
import tachiyomi.core.provider.runtime.ProviderRuntimeInvocationRequest
import tachiyomi.core.provider.runtime.ProviderRuntimeInvocationResponse
import tachiyomi.core.provider.runtime.ProviderRuntimeLimitsDto
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderMalformedResultStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderPageFailureStage
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer
import tachiyomi.domain.tsuzuki.provider.DefaultProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilities
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilityRef
import tachiyomi.domain.tsuzuki.provider.ProviderDescriptor
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderOrigin
import tachiyomi.domain.tsuzuki.provider.ProviderPermissionSet
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration
import tachiyomi.domain.tsuzuki.provider.ProviderRuntimeKind
import tachiyomi.domain.tsuzuki.provider.ProviderVersion
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterObservation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderErrorCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderLookupFailureCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderManagedResourceResolver
import tachiyomi.domain.tsuzuki.provider.reading.ProviderPage
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingChaptersRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingDelivery
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingDiagnosticScope
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingLookupRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingPagesRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingSourceAccessBlockReason
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkDetailOutcome
import tachiyomi.domain.tsuzuki.provider.reading.toProviderError

class ScriptProviderReadingGatewayTest {

    private val providerId = ProviderId("org.example.reader")
    private val manifest = ProviderScriptManifest(
        manifestVersion = 1,
        id = providerId.value,
        name = "Example Reader",
        version = ProviderManifestVersion("1.0.0", 1),
        minHostApi = 1,
        entrypoint = "main.js",
        capabilities = listOf(
            ProviderManifestCapability("reading.lookup", 1),
            ProviderManifestCapability("reading.chapters", 1),
            ProviderManifestCapability("reading.pages", 1),
        ),
        permissions = ProviderManifestPermissions(
            network = ProviderManifestNetworkPermission(
                origins = setOf("https://reader.example", "https://cdn.example"),
            ),
        ),
        contentLanguages = setOf("en"),
    )
    private val activePackage = ActiveProviderScriptPackage(
        repositoryId = "repo.example",
        versionCode = 1,
        bytes = "package".encodeToByteArray(),
        parsed = ParsedProviderPackage(
            manifest = manifest,
            entries = mapOf("main.js" to "export default {}".encodeToByteArray()),
        ),
    )

    @Test
    fun `code11 initial MangaDot chapter page receives bounded native snapshot timeout grace`() = runBlocking {
        val mangaAllId = ProviderId("app.tsuzuki.mangaall")
        val mangaAllManifest = ProviderScriptManifest(
            manifestVersion = 1,
            id = mangaAllId.value,
            name = "MangaALL",
            version = ProviderManifestVersion("1.0.0", 11),
            minHostApi = 2,
            entrypoint = "main.js",
            capabilities = listOf(ProviderManifestCapability("reading.chapters", 1)),
            permissions = ProviderManifestPermissions(
                network = ProviderManifestNetworkPermission(
                    origins = setOf("https://mangadot.net"),
                    localNetwork = false,
                ),
                mangaAllChapterSnapshot = ProviderManifestMangaAllChapterSnapshotPermission(enabled = true),
            ),
            contentLanguages = setOf("en", "pt-br"),
        )
        val package11 = ActiveProviderScriptPackage(
            repositoryId = "repo.example",
            versionCode = 11,
            bytes = "package11".encodeToByteArray(),
            parsed = ParsedProviderPackage(
                manifest = mangaAllManifest,
                entries = mapOf("main.js" to "export default {}".encodeToByteArray()),
            ),
        )
        val descriptor = ProviderDescriptor(
            id = mangaAllId,
            name = "MangaALL",
            version = ProviderVersion("1.0.0", 11),
            origin = ProviderOrigin.Repository("repo.example"),
            runtime = ProviderRuntimeKind.SCRIPT,
            capabilities = setOf(ProviderCapabilities.ReadingChaptersV1),
            permissions = ProviderPermissionSet(),
            settings = emptyList(),
            contentLanguages = setOf("en", "pt-br"),
        )
        var captured: ProviderRuntimeInvocationRequest? = null
        var capturedPolicy: ProviderHostInvocationPolicy? = null
        val gateway = gateway(
            providerIdOverride = mangaAllId,
            packageOverride = package11,
            descriptorOverride = descriptor,
        ) { request, _, _, policy ->
            captured = request
            capturedPolicy = policy
            ProviderRuntimeInvocationResponse.success("""{"items":[],"nextCursor":null}""")
        }

        // A manifest permission on a synthetic package is not an installed
        // repository grant for automatic discovery, even with code11.
        gateway.supportsNativeChapterCoverage(
            ProviderBindingRef(mangaAllId, "en", "mangadot:131"),
            11L,
        ) shouldBe false
        captured shouldBe null

        val result = gateway.chapters(
            mangaAllId,
            ProviderReadingChaptersRequest(
                binding = ProviderBindingRef(mangaAllId, "en", "mangadot:131"),
            ),
        )

        (result is ProviderCallResult.Success) shouldBe true
        captured!!.limits.wallClockTimeoutMs shouldBe 6_500L
        captured!!.limits.jsExecutionTimeoutMs shouldBe 6_000L
        (ProviderHostModule.MANGAALL_CHAPTER_SNAPSHOT in captured!!.hostModules) shouldBe true
        (ProviderHostModule.MANGAALL_CHAPTER_SNAPSHOT in capturedPolicy!!.allowedHostModules()) shouldBe true
    }

    @Test
    fun `code18 chapter and page requests reach runtime without widening locale permissions`() = runBlocking {
        val id = ProviderId("app.tsuzuki.mangaall")
        val version = ProviderManifestVersion("0.7.5", 18)
        val languages = setOf("en", "pt-br", "pt", "es")
        val code18Manifest = manifest.copy(
            id = id.value,
            name = "MangaALL",
            version = version,
            minHostApi = 2,
            contentLanguages = languages,
            permissions = ProviderManifestPermissions(
                network = ProviderManifestNetworkPermission(origins = setOf("https://mangadot.net")),
                mangaAllChapterSnapshot = ProviderManifestMangaAllChapterSnapshotPermission(enabled = true),
            ),
        )
        val code18Package = activePackage.copy(
            versionCode = 18,
            parsed = activePackage.parsed.copy(manifest = code18Manifest),
        )
        val descriptor = ProviderDescriptor(
            id = id,
            name = "MangaALL",
            version = ProviderVersion("0.7.5", 18),
            origin = ProviderOrigin.Repository("repo.example"),
            runtime = ProviderRuntimeKind.SCRIPT,
            capabilities = setOf(
                ProviderCapabilities.ReadingLookupV1,
                ProviderCapabilities.ReadingChaptersV1,
                ProviderCapabilities.ReadingPagesV1,
            ),
            permissions = ProviderPermissionSet(),
            settings = emptyList(),
            contentLanguages = languages,
        )
        val invoked = mutableListOf<String>()
        val gateway = gateway(
            providerIdOverride = id,
            packageOverride = code18Package,
            descriptorOverride = descriptor,
        ) { request, _, _, _ ->
            request.artifactVersionCode shouldBe 18L
            invoked += request.capabilityId
            when (request.capabilityId) {
                "reading.chapters" -> ProviderRuntimeInvocationResponse.success(
                    """{"items":[{"providerChapterId":"mangadot:uploads:7","rawLabel":"7","language":"pt-br"}]}""",
                )
                "reading.pages" -> ProviderRuntimeInvocationResponse.success(
                    """{"type":"page_list","pages":[{"url":"https://mangadot.net/001.jpg"}]}""",
                )
                else -> error("Unexpected capability")
            }
        }
        val binding = ProviderBindingRef(id, "pt-br", "mangadot:131")
        val result = gateway.chapters(id, ProviderReadingChaptersRequest(binding)) as ProviderCallResult.Success
        result.value.items.single().providerChapterId shouldBe "mangadot:uploads:7"
        result.value.items.single().language shouldBe "pt-br"
        val pageRequest = ProviderReadingPagesRequest(binding, "mangadot:uploads:7")
        val pages = gateway.pages(id, pageRequest) as ProviderCallResult.Success
        (pages.value as ProviderReadingDelivery.PageList).pages.single().url shouldBe "https://mangadot.net/001.jpg"
        invoked shouldBe listOf("reading.chapters", "reading.pages")

        for (denied in listOf(
            binding.copy(facetId = "es-la"),
            binding.copy(externalWorkId = "kagane:series"),
            binding.copy(externalWorkId = "onisaga:fixture"),
        )) {
            (gateway.chapters(id, ProviderReadingChaptersRequest(denied)) as ProviderCallResult.Failure)
                .error.code shouldBe ProviderErrorCode.UNAVAILABLE
            (gateway.pages(id, pageRequest.copy(binding = denied)) as ProviderCallResult.Failure)
                .error.code shouldBe ProviderErrorCode.UNAVAILABLE
        }
        invoked shouldBe listOf("reading.chapters", "reading.pages")
    }

    @Test
    fun `reviewed page capability has bounded time without widening permissions`() = runBlocking {
        val id = ProviderId("app.tsuzuki.mangaall")
        val defaultLimits = ProviderRuntimeLimitsDto()
        val customLimits = defaultLimits.copy(wallClockTimeoutMs = 9_000L)
        val origins = setOf("https://mangadot.net")
        for ((code, supplied) in listOf(18L to defaultLimits, 19L to defaultLimits, 19L to customLimits)) {
            val versionName = if (code == 18L) "0.7.5" else "0.7.6"
            val version = ProviderManifestVersion(versionName, code)
            val active = activePackage.copy(
                versionCode = code,
                parsed = activePackage.parsed.copy(
                    manifest = manifest.copy(
                        id = id.value,
                        version = version,
                        minHostApi = 2,
                        permissions = ProviderManifestPermissions(
                            network = ProviderManifestNetworkPermission(origins = origins, localNetwork = false),
                        ),
                    ),
                ),
            )
            val descriptor = ProviderDescriptor(
                id = id,
                name = "MangaALL",
                version = ProviderVersion(versionName, code),
                origin = ProviderOrigin.Repository("repo.example"),
                runtime = ProviderRuntimeKind.SCRIPT,
                capabilities = setOf(ProviderCapabilities.ReadingPagesV1),
                permissions = ProviderPermissionSet(),
                settings = emptyList(),
                contentLanguages = setOf("en"),
            )
            var invocations = 0
            val gateway = gateway(
                providerIdOverride = id,
                packageOverride = active,
                descriptorOverride = descriptor,
                runtimeLimits = supplied,
            ) { request, _, _, policy ->
                invocations++
                request.capabilityId shouldBe "reading.pages"
                request.capabilityVersion shouldBe 1
                request.limits shouldBe if (code == 19L && supplied == defaultLimits) {
                    defaultLimits.copy(wallClockTimeoutMs = 8_500L, jsExecutionTimeoutMs = 8_000L)
                } else {
                    supplied
                }
                policy.networkOrigins shouldBe origins
                policy.allowLocalNetwork shouldBe false
                (ProviderHostModule.MANGAALL_CHAPTER_SNAPSHOT in request.hostModules) shouldBe false
                ProviderRuntimeInvocationResponse.success(
                    """{"type":"page_list","pages":[{"url":"https://mangadot.net/001.jpg"}]}""",
                )
            }
            val binding = ProviderBindingRef(id, "en", "mangadot:131")
            val request = ProviderReadingPagesRequest(binding, "mangadot:uploads:7")
            val result = gateway.pages(id, request) as ProviderCallResult.Success
            val pages = result.value as ProviderReadingDelivery.PageList
            pages.pages.single().url shouldBe "https://mangadot.net/001.jpg"
            val denied = gateway.pages(id, request.copy(binding = binding.copy(facetId = "es-la")))
            (denied is ProviderCallResult.Failure) shouldBe true
            invocations shouldBe 1
        }
    }

    @Test
    fun `MangaFire reader checks stored identity without replacing same-number chapters`(): Unit = runBlocking {
        val binding = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangafire:fixture")
        val request = ProviderReadingPagesRequest(binding, "mangafire:1234567")
        val other = ProviderChapterObservation("mangafire:7654321", "Ch. 1", rawNumber = 1.0, language = "en")
        val exact = other.copy(providerChapterId = request.providerChapterId)
        val incomplete = DiagnosticProviderPageFailureStage.READER_404_INVENTORY_INCOMPLETE
        var calls = 0
        checkFireInventory(request) {
            it.binding shouldBe binding
            calls++
            if (it.cursor == null) {
                ProviderCallResult.Success(ProviderPage(listOf(other), ProviderCursor("next")))
            } else {
                it.cursor?.value shouldBe "next"
                ProviderCallResult.Success(ProviderPage(listOf(exact), null))
            }
        } shouldBe DiagnosticProviderPageFailureStage.READER_404_ID_LISTED
        calls shouldBe 2
        checkFireInventory(request) {
            ProviderCallResult.Success(ProviderPage(listOf(other), null))
        } shouldBe DiagnosticProviderPageFailureStage.READER_404_ID_NOT_LISTED
        checkFireInventory(request) {
            ProviderCallResult.Success(ProviderPage(listOf(exact.copy(language = "es")), null))
        } shouldBe incomplete
        checkFireInventory(request) {
            ProviderCallResult.Success(ProviderPage(emptyList<ProviderChapterObservation>(), null))
        } shouldBe incomplete
        calls = 0
        checkFireInventory(request) {
            calls++
            ProviderCallResult.Success(ProviderPage(listOf(other), ProviderCursor("loop")))
        } shouldBe incomplete
        calls shouldBe 2
        calls = 0
        checkFireInventory(request) {
            calls++
            ProviderCallResult.Success(ProviderPage(listOf(other), ProviderCursor("cursor-$calls")))
        } shouldBe incomplete
        calls shouldBe 3
    }

    @Test
    fun `unconfigured source blocks direct reading without suppressing independent facets`(): Unit = runBlocking {
        val id = ProviderId("app.tsuzuki.mangaall")
        val fire = ProviderBindingRef(id, "en", "mangafire:work-fixture")
        val dot = ProviderBindingRef(id, "en", "mangadot:317")
        val blocked = ProviderCallResult.Failure(
            ProviderReadingSourceAccessBlockReason.ACCESS_PREREQUISITE_MISSING.toProviderError(),
        )
        for (versionCode in 18L..21L) {
            for (configured in listOf(false, true)) {
                val versionName = if (versionCode == 18L) "0.7.5" else "0.7.6"
                val active = activePackage.copy(
                    versionCode = versionCode,
                    parsed = activePackage.parsed.copy(
                        manifest = manifest.copy(
                            id = id.value,
                            version = ProviderManifestVersion(versionName, versionCode),
                            minHostApi = 2,
                            permissions = ProviderManifestPermissions(
                                network = ProviderManifestNetworkPermission(
                                    origins = setOf("https://mangafire.to", "https://mangadot.net"),
                                    localNetwork = false,
                                ),
                            ),
                        ),
                    ),
                )
                val descriptor = ProviderDescriptor(
                    id = id,
                    name = "MangaALL",
                    version = ProviderVersion(versionName, versionCode),
                    origin = ProviderOrigin.Repository("repo.example"),
                    runtime = ProviderRuntimeKind.SCRIPT,
                    capabilities = setOf(
                        ProviderCapabilities.ReadingLookupV1,
                        ProviderCapabilities.ReadingChaptersV1,
                        ProviderCapabilities.ReadingPagesV1,
                    ),
                    permissions = ProviderPermissionSet(),
                    settings = emptyList(),
                    contentLanguages = setOf("en"),
                )
                val calls = mutableListOf<String>()
                val reader = gateway(
                    providerIdOverride = id,
                    packageOverride = active,
                    descriptorOverride = descriptor,
                    hasMangaFireV2MaterialSource = configured,
                ) { request, _, _, _ ->
                    calls += request.capabilityId
                    when (request.capabilityId) {
                        "reading.lookup" -> ProviderRuntimeInvocationResponse.success(
                            """{"items":[],"nextCursor":null}""",
                        )
                        else -> ProviderRuntimeInvocationResponse.failure(ProviderRuntimeFailureCode.HOST_ERROR)
                    }
                }
                val shouldBlock = versionCode in 19L..21L && !configured
                reader.sourceAccessBlockReason(fire, versionCode) shouldBe if (shouldBlock) {
                    ProviderReadingSourceAccessBlockReason.ACCESS_PREREQUISITE_MISSING
                } else {
                    null
                }
                val first = reader.chapters(id, ProviderReadingChaptersRequest(fire))
                val second = reader.pages(id, ProviderReadingPagesRequest(fire, "mangafire:1"))
                if (shouldBlock) {
                    first shouldBe blocked
                    second shouldBe blocked
                    calls shouldBe emptyList()
                } else {
                    // Configuration presence is not a new grant or a promise of working access.
                    (first as ProviderCallResult.Failure).error.code shouldBe ProviderErrorCode.HOST_ERROR
                    (second as ProviderCallResult.Failure).error.code shouldBe ProviderErrorCode.HOST_ERROR
                    calls shouldBe listOf("reading.chapters", "reading.pages")
                }
                calls.clear()
                reader.sourceAccessBlockReason(dot, versionCode) shouldBe null
                reader.sourceAccessBlockReason(fire.copy(providerId = providerId), versionCode) shouldBe null
                reader.sourceAccessBlockReason(fire.copy(facetId = "es-la"), versionCode) shouldBe null
                // Code20 still requires a configured source; it is not an unconditional grant.
                reader.sourceAccessBlockReason(fire, 20L) shouldBe if (!configured) {
                    ProviderReadingSourceAccessBlockReason.ACCESS_PREREQUISITE_MISSING
                } else {
                    null
                }
                reader.pages(id, ProviderReadingPagesRequest(dot, "mangadot:uploads:1"))
                reader.lookup(id, ProviderReadingLookupRequest(titles = listOf("Fixture")))
                calls shouldBe listOf("reading.pages", "reading.lookup")
            }
        }
    }

    @Test
    fun `lookup invokes exact capability with manifest-derived authority and decodes bounded result`() = runBlocking {
        var captured: ProviderRuntimeInvocationRequest? = null
        var capturedPolicy: ProviderHostInvocationPolicy? = null
        var capturedInput: String? = null
        val gateway = gateway { request, _, input, policy ->
            captured = request
            capturedPolicy = policy
            capturedInput = input
            ProviderRuntimeInvocationResponse.success(
                """
                {
                  "items": [
                    {
                      "externalWorkId": "work-42",
                      "title": "Tsuzuki",
                      "aliases": ["Tsuzuki Alt"],
                      "url": "https://reader.example/title/42",
                      "language": "en",
                      "chapterCount": 123,
                      "authors": ["Hiromu Arakawa"],
                      "detailOutcome": "DETAIL_FAILED",
                      "detailHttpStatus": 503
                    }
                  ],
                  "nextCursor": "next"
                }
                """.trimIndent(),
            )
        }

        val result = gateway.lookup(
            providerId,
            ProviderReadingLookupRequest(titles = listOf("Tsuzuki")),
        )

        val success = result as ProviderCallResult.Success
        success.value.items.single().externalWorkId shouldBe "work-42"
        success.value.items.single().title shouldBe "Tsuzuki"
        success.value.items.single().chapterCount shouldBe 123
        success.value.items.single().authors shouldBe listOf("Hiromu Arakawa")
        success.value.items.single().detailOutcome shouldBe ProviderWorkDetailOutcome.DETAIL_FAILED
        success.value.items.single().detailHttpStatus shouldBe 503
        success.value.nextCursor?.value shouldBe "next"

        captured?.capabilityId shouldBe "reading.lookup"
        captured?.capabilityVersion shouldBe 1
        captured?.artifactVersionCode shouldBe 1L
        captured?.configurationFingerprint shouldBe "config-v1"
        capturedPolicy?.networkOrigins shouldBe setOf("https://reader.example", "https://cdn.example")
        captured?.hostModules shouldBe capturedPolicy?.allowedHostModules()

        val input = Json.parseToJsonElement(requireNotNull(capturedInput)).jsonObject
        input["titles"]!!.toString() shouldBe """["Tsuzuki"]"""
        input["cursor"] shouldBe null
        input["diagnosticsVersion"]?.jsonPrimitive?.int shouldBe 1
        input["editorialEvidenceVersion"]?.jsonPrimitive?.int shouldBe 1
    }

    @Test
    fun `candidate coverage keeps source page facts separate from canonical totals`() = runBlocking {
        var requestJson: String? = null
        val gateway = gateway { _, _, input, _ ->
            requestJson = input
            ProviderRuntimeInvocationResponse.success(
                """
                {"items":[{"externalWorkId":"0w5k","title":"Chainsaw Man",
                  "coverageOutcome":"OBSERVED","coverageObservedCount":101,
                  "coverageMinMilli":1000,"coverageMaxMilli":101000,
                  "coverageHasMore":true}],"nextCursor":null}
                """.trimIndent(),
            )
        }
        val response = gateway.lookup(
            providerId,
            ProviderReadingLookupRequest(
                titles = listOf("Chainsaw Man"),
                coverageEvidenceVersion = 1,
                requestedLanguage = "pt-br",
            ),
        ) as ProviderCallResult.Success
        val item = response.value.items.single()
        item.coverageOutcome shouldBe tachiyomi.domain.tsuzuki.provider.reading.ProviderCoverageOutcome.OBSERVED
        item.coverageObservedCount shouldBe 101
        item.coverageMinMilli shouldBe 1000
        item.coverageMaxMilli shouldBe 101000
        item.coverageHasMore shouldBe true
        val json = Json.parseToJsonElement(requireNotNull(requestJson)).jsonObject
        json["coverageEvidenceVersion"]?.jsonPrimitive?.int shouldBe 1
        json["requestedLanguage"]?.jsonPrimitive?.content shouldBe "pt-br"
    }

    @Test
    fun `lookup source failure stays failure with a classified HTTP challenge`() = runBlocking {
        val gateway = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """{"items":[],"nextCursor":null,"lookupFailureCode":"CHALLENGE_BLOCKED","lookupHttpStatus":403}""",
            )
        }
        val result = gateway.lookup(providerId, ProviderReadingLookupRequest(titles = listOf("Vagabond")))
        val failure = result as ProviderCallResult.Failure
        failure.error.code shouldBe ProviderErrorCode.SOURCE_READ_ERROR
        failure.error.sourceFailureCode shouldBe ProviderLookupFailureCode.CHALLENGE_BLOCKED
        failure.error.httpStatus shouldBe 403
    }

    @Test
    fun `source 503 remains retryable and invalid status fails closed`() = runBlocking {
        val serverFailure = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """{"items":[],"lookupFailureCode":"HTTP_ERROR","lookupHttpStatus":503}""",
            )
        }
        val failed = serverFailure.lookup(providerId, ProviderReadingLookupRequest(listOf("Vagabond")))
        (failed as ProviderCallResult.Failure).error.apply {
            code shouldBe ProviderErrorCode.SOURCE_READ_ERROR
            sourceFailureCode shouldBe ProviderLookupFailureCode.HTTP_ERROR
            retryable shouldBe true
            httpStatus shouldBe 503
        }
        val tampered = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """{"items":[],"lookupFailureCode":"CHALLENGE_BLOCKED","lookupHttpStatus":999}""",
            )
        }
        val invalid = tampered.lookup(providerId, ProviderReadingLookupRequest(listOf("Vagabond")))
        (invalid as ProviderCallResult.Failure).error.code shouldBe ProviderErrorCode.MALFORMED_RESULT
    }

    @Test
    fun `malformed lookup identifies runtime schema and candidate contract failures`() = runBlocking {
        val runtime = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.failure(ProviderRuntimeFailureCode.MALFORMED_RESULT)
        }
        val invalidSchema = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success("""{"items":[{"externalWorkId":123,"title":"Title"}]}""")
        }
        val invalidCandidate = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """{"items":[{"externalWorkId":"work","title":"Title","aliases":["${"x".repeat(1025)}"]}]}""",
            )
        }

        val request = ProviderReadingLookupRequest(listOf("Title"))
        (runtime.lookup(providerId, request) as ProviderCallResult.Failure)
            .error.malformedStage shouldBe DiagnosticProviderMalformedResultStage.RUNTIME_PAYLOAD
        (invalidSchema.lookup(providerId, request) as ProviderCallResult.Failure)
            .error.malformedStage shouldBe DiagnosticProviderMalformedResultStage.SCHEMA_DECODE
        val invalidCandidateError = invalidCandidate.lookup(providerId, request) as ProviderCallResult.Failure
        invalidCandidateError.error.malformedStage shouldBe DiagnosticProviderMalformedResultStage.CONTRACT_VALIDATION
    }

    @Test
    fun `legacy empty lookup stays complete but malformed provenance fails closed`() = runBlocking {
        val empty = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success("""{"items":[],"nextCursor":null}""")
        }
        ((empty.lookup(providerId, ProviderReadingLookupRequest(listOf("Vagabond")))) as ProviderCallResult.Success)
            .value.items shouldBe emptyList()

        val invalid = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """{"items":[{"externalWorkId":"work","title":"Title"}],"lookupFailureCode":"HTTP_ERROR","lookupHttpStatus":503}""",
            )
        }
        val invalidResult = invalid.lookup(providerId, ProviderReadingLookupRequest(listOf("Vagabond")))
        (invalidResult as ProviderCallResult.Failure).error.code shouldBe ProviderErrorCode.MALFORMED_RESULT
    }

    @Test
    fun `legacy reading candidates without detail provenance are accepted`() = runBlocking {
        val gateway = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """
                {
                  "items": [
                    {"externalWorkId":"legacy-work","title":"Vagabond","aliases":[],"language":"en"}
                  ],
                  "nextCursor":null
                }
                """.trimIndent(),
            )
        }
        val result = gateway.lookup(
            providerId,
            ProviderReadingLookupRequest(titles = listOf("Vagabond")),
        )
        val candidate = (result as ProviderCallResult.Success).value.items.single()
        candidate.externalWorkId shouldBe "legacy-work"
        candidate.detailOutcome shouldBe null
        candidate.detailHttpStatus shouldBe null
    }

    @Test
    fun `chapters require matching provider binding and preserve observations as provider data`() = runBlocking {
        var invocations = 0
        val gateway = gateway { request, _, _, _ ->
            invocations += 1
            request.capabilityId shouldBe "reading.chapters"
            ProviderRuntimeInvocationResponse.success(
                """
                {
                  "items": [
                    {
                      "providerChapterId": "chapter-12",
                      "rawLabel": "Vol. 3 Ch. 12.5 — Bonus",
                      "rawNumber": 12.5,
                      "volume": 3,
                      "title": "Bonus",
                      "language": "en",
                      "scanlationGroup": "Group",
                      "releaseDateMillis": 1234
                    }
                  ],
                  "nextCursor": null
                }
                """.trimIndent(),
            )
        }
        val binding = ProviderBindingRef(providerId, "en", "work-42")

        val success = gateway.chapters(
            providerId,
            ProviderReadingChaptersRequest(binding),
        ) as ProviderCallResult.Success

        success.value.items.single().providerChapterId shouldBe "chapter-12"
        success.value.items.single().rawNumber shouldBe 12.5
        invocations shouldBe 1

        val mismatch = gateway.chapters(
            providerId,
            ProviderReadingChaptersRequest(
                binding.copy(providerId = ProviderId("org.example.other")),
            ),
        )
        mismatch shouldBe ProviderCallResult.Failure(
            error = tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                code = ProviderErrorCode.MALFORMED_RESULT,
                retryable = false,
            ),
        )
        invocations shouldBe 1
    }

    @Test
    fun `page list is constrained to manifest network origins before reaching Reader`() = runBlocking {
        val allowed = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """
                {
                  "type": "page_list",
                  "pages": [
                    {
                      "url": "https://cdn.example/001.jpg",
                      "headers": {"Referer": "https://reader.example/"}
                    }
                  ]
                }
                """.trimIndent(),
            )
        }
        val request = ProviderReadingPagesRequest(
            binding = ProviderBindingRef(providerId, "en", "work-42"),
            providerChapterId = "chapter-1",
        )

        val success = allowed.pages(providerId, request) as ProviderCallResult.Success
        val delivery = success.value as ProviderReadingDelivery.PageList
        delivery.pages.single().url shouldBe "https://cdn.example/001.jpg"
        delivery.pages.single().allowedOrigins shouldBe
            setOf("https://reader.example", "https://cdn.example")
        delivery.pages.single().allowLocalNetwork shouldBe false

        val escaped = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """
                {
                  "type": "page_list",
                  "pages": [{"url": "https://evil.example/001.jpg", "headers": {}}]
                }
                """.trimIndent(),
            )
        }
        // A forbidden CDN is a typed network-policy rejection, not a
        // generic malformed result. Reader logs need to distinguish them.
        escaped.pages(providerId, request) shouldBe ProviderCallResult.Failure(
            tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                ProviderErrorCode.NETWORK_POLICY,
                retryable = false,
            ),
        )
    }

    @Test
    fun `Reader page failure envelope carries only a closed stage`() = runBlocking {
        val request = ProviderReadingPagesRequest(
            binding = ProviderBindingRef(providerId, "en", "work-42"),
            providerChapterId = "chapter-1",
        )
        var requestedVersion: Int? = null
        val typed = gateway { _, _, input, _ ->
            requestedVersion = Json.parseToJsonElement(input).jsonObject["diagnosticsVersion"]
                ?.jsonPrimitive?.int
            ProviderRuntimeInvocationResponse.success(
                """{"type":"page_failure","pageFailureStage":"AT_HOME_REQUEST_FAILED"}""",
            )
        }
        typed.pages(providerId, request) shouldBe ProviderCallResult.Failure(
            tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                code = ProviderErrorCode.SOURCE_READ_ERROR,
                retryable = false,
                pageFailureStage = DiagnosticProviderPageFailureStage.AT_HOME_REQUEST_FAILED,
            ),
        )
        requestedVersion shouldBe 2

        val untrusted = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """{"type":"page_failure","pageFailureStage":"untrusted token"}""",
            )
        }
        (untrusted.pages(providerId, request) as ProviderCallResult.Failure)
            .error.code shouldBe ProviderErrorCode.MALFORMED_RESULT

        val mixed = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """{"type":"page_list","pages":[{"url":"https://cdn.example/1.jpg"}],"pageFailureStage":"AT_HOME_REQUEST_FAILED"}""",
            )
        }
        (mixed.pages(providerId, request) as ProviderCallResult.Failure)
            .error.code shouldBe ProviderErrorCode.MALFORMED_RESULT
    }

    @Test
    fun `verified promoted managed file is accepted as Provider delivery`() = runBlocking {
        val gateway = gateway(
            managedResources = ProviderManagedResourceResolver { providerId, resource, format ->
                if (
                    providerId == this@ScriptProviderReadingGatewayTest.providerId &&
                    resource.value == "managed:verified" &&
                    format == tachiyomi.domain.tsuzuki.provider.reading.ProviderManagedFileFormat.CBZ
                ) {
                    "content://provider/verified.cbz"
                } else {
                    null
                }
            },
        ) { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """{"type":"managed_file","resource":"managed:verified","format":"CBZ"}""",
            )
        }

        gateway.pages(
            providerId,
            ProviderReadingPagesRequest(
                binding = ProviderBindingRef(providerId, null, "work-42"),
                providerChapterId = "chapter-1",
            ),
        ) shouldBe ProviderCallResult.Success(
            ProviderReadingDelivery.ManagedFile(
                resource = tachiyomi.domain.tsuzuki.provider.reading.ProviderManagedResourceRef(
                    "managed:verified",
                ),
                format = tachiyomi.domain.tsuzuki.provider.reading.ProviderManagedFileFormat.CBZ,
            ),
        )
    }

    @Test
    fun `managed file result fails closed until host-owned promotion exists`() = runBlocking {
        val gateway = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.success(
                """{"type":"managed_file","resource":"managed:unowned","format":"CBZ"}""",
            )
        }

        gateway.pages(
            providerId,
            ProviderReadingPagesRequest(
                binding = ProviderBindingRef(providerId, null, "work-42"),
                providerChapterId = "chapter-1",
            ),
        ) shouldBe ProviderCallResult.Failure(
            tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                ProviderErrorCode.MALFORMED_RESULT,
                retryable = false,
            ),
        )
    }

    @Test
    fun `disabled page capability is never invoked even if manifest still declares pages`() = runBlocking {
        var invoked = false
        val chaptersOnly = gateway(
            enabledCapabilities = setOf(
                ProviderCapabilities.ReadingLookupV1,
                ProviderCapabilities.ReadingChaptersV1,
            ),
        ) { _, _, _, _ ->
            invoked = true
            error("disabled reading.pages capability must not reach isolated runtime")
        }

        chaptersOnly.pages(
            providerId,
            ProviderReadingPagesRequest(
                binding = ProviderBindingRef(providerId, "en", "work-42"),
                providerChapterId = "chapter-1",
            ),
        ) shouldBe ProviderCallResult.Failure(
            tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                ProviderErrorCode.UNAVAILABLE,
                retryable = false,
            ),
        )
        invoked shouldBe false
    }

    @Test
    fun `revoking page capability during script invocation discards its returned content`() = runBlocking {
        var canReadPages = true
        var invocations = 0
        val revoked = gateway(
            enabledCapabilitiesProvider = {
                setOf(
                    ProviderCapabilities.ReadingLookupV1,
                    ProviderCapabilities.ReadingChaptersV1,
                ) + if (canReadPages) setOf(ProviderCapabilities.ReadingPagesV1) else emptySet()
            },
        ) { _, _, _, _ ->
            invocations++
            canReadPages = false
            ProviderRuntimeInvocationResponse.success(
                """{"type":"page_list","pages":[{"url":"https://cdn.example/page.jpg"}]}""",
            )
        }

        revoked.pages(
            providerId,
            ProviderReadingPagesRequest(
                binding = ProviderBindingRef(providerId, "en", "work-42"),
                providerChapterId = "chapter-1",
            ),
        ) shouldBe ProviderCallResult.Failure(
            tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                ProviderErrorCode.UNAVAILABLE,
                retryable = false,
            ),
        )
        invocations shouldBe 1
    }

    @Test
    fun `builtin registration cannot execute a colliding legacy script package`() = runBlocking {
        var invoked = false
        val builtin = ProviderDescriptor(
            id = providerId,
            name = "Builtin Reader",
            version = ProviderVersion("1.0.0", 1),
            origin = ProviderOrigin.Builtin,
            runtime = ProviderRuntimeKind.BUILTIN,
            capabilities = setOf(ProviderCapabilities.ReadingLookupV1),
            permissions = ProviderPermissionSet(),
            settings = emptyList(),
            contentLanguages = emptySet(),
        )
        val registry = DefaultProviderRegistry(
            registrations = {
                listOf(
                    ProviderRegistration(
                        descriptor = builtin,
                        lifecycleStatus = ProviderLifecycleStatus.ENABLED,
                        configurationFingerprint = "builtin-v1",
                    ),
                )
            },
        )
        val gateway = ScriptProviderReadingGateway(
            registry = registry,
            packageSource = ActiveProviderScriptPackageSource { activePackage },
            invokePackage = ProviderPackageCapabilityInvoker { _, _, _, _ ->
                invoked = true
                error("colliding script must never execute")
            },
            invocationIdFactory = { "reading-collision-test" },
        )

        gateway.lookup(
            providerId,
            ProviderReadingLookupRequest(listOf("Title")),
        ) shouldBe ProviderCallResult.Failure(
            tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                ProviderErrorCode.UNAVAILABLE,
                retryable = false,
            ),
        )
        invoked shouldBe false
    }

    @Test
    fun `runtime error categories survive the reading gateway without losing cause`() = runBlocking {
        val cases = listOf(
            Triple(ProviderRuntimeFailureCode.SCRIPT_ERROR, ProviderErrorCode.SCRIPT_ERROR, false),
            Triple(ProviderRuntimeFailureCode.PACKAGE_INVALID, ProviderErrorCode.PACKAGE_INVALID, false),
            Triple(ProviderRuntimeFailureCode.MALFORMED_REQUEST, ProviderErrorCode.MALFORMED_REQUEST, false),
            Triple(ProviderRuntimeFailureCode.SOURCE_TOO_LARGE, ProviderErrorCode.SOURCE_TOO_LARGE, false),
            Triple(ProviderRuntimeFailureCode.SOURCE_READ_ERROR, ProviderErrorCode.SOURCE_READ_ERROR, false),
            Triple(ProviderRuntimeFailureCode.INVOCATION_CONFLICT, ProviderErrorCode.INVOCATION_CONFLICT, true),
            Triple(ProviderRuntimeFailureCode.HOST_ERROR, ProviderErrorCode.HOST_ERROR, true),
        )
        for ((runtimeCode, expectedCode, retryable) in cases) {
            val reader = gateway { _, _, _, _ ->
                ProviderRuntimeInvocationResponse.failure(runtimeCode)
            }
            reader.lookup(providerId, ProviderReadingLookupRequest(listOf("Vagabond"))) shouldBe
                ProviderCallResult.Failure(
                    tachiyomi.domain.tsuzuki.provider.reading.ProviderError(expectedCode, retryable),
                )
        }
    }

    @Test
    fun `disabled stale or runtime-failed providers fail closed with typed domain errors`() = runBlocking {
        var invoked = false
        val disabled = gateway(
            lifecycle = ProviderLifecycleStatus.DISABLED,
        ) { _, _, _, _ ->
            invoked = true
            error("must not invoke")
        }

        disabled.lookup(providerId, ProviderReadingLookupRequest(listOf("Title"))) shouldBe
            ProviderCallResult.Failure(
                tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                    ProviderErrorCode.UNAVAILABLE,
                    retryable = false,
                ),
            )
        invoked shouldBe false

        val timeout = gateway { _, _, _, _ ->
            ProviderRuntimeInvocationResponse.failure(ProviderRuntimeFailureCode.TIMEOUT)
        }
        timeout.lookup(providerId, ProviderReadingLookupRequest(listOf("Title"))) shouldBe
            ProviderCallResult.Failure(
                tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                    ProviderErrorCode.TIMEOUT,
                    retryable = true,
                ),
            )

        val stale = gateway(
            packageOverride = activePackage.copy(versionCode = 2),
        ) { _, _, _, _ ->
            invoked = true
            error("must not invoke")
        }
        stale.lookup(providerId, ProviderReadingLookupRequest(listOf("Title"))) shouldBe
            ProviderCallResult.Failure(
                tachiyomi.domain.tsuzuki.provider.reading.ProviderError(
                    ProviderErrorCode.UNAVAILABLE,
                    retryable = false,
                ),
            )
    }

    @Test
    fun `router telemetry links to the correct host title and facet without changing input`() = runBlocking {
        val id = ProviderId("app.tsuzuki.mangaall")
        val active = activePackage.copy(parsed = activePackage.parsed.copy(manifest = manifest.copy(id = id.value)))
        val session = "00000000-0000-0000-0000-000000000001"
        val target = "00000000-0000-0000-0000-000000000002"
        val titleRef = "0123456789abcdef"
        val events = mutableListOf<StructuredDiagnosticEvent>()
        val recorder = mockk<StructuredDiagnosticRecorder>()
        every { recorder.sessionId } returns session
        every { recorder.detailedCaptureActive } returns true
        every { recorder.record(any()) } answers { events += firstArg<StructuredDiagnosticEvent>() }
        val gateway = gateway(
            providerIdOverride = id,
            packageOverride = active,
            diagnostics = recorder,
        ) { request, _, input, _ ->
            input.contains(target) shouldBe false
            input.contains(titleRef) shouldBe false
            val message = "mangaall_router_v1:" +
                """{"stage":"lookup","source":"mangadex","language":"en","outcome":"started"}"""
            events += requireNotNull(
                decodeMangaAllRouterDiagnostic(id.value, request.invocationId, message, session, 1),
            )
            ProviderRuntimeInvocationResponse.success("""{"items":[],"nextCursor":null}""")
        }

        val result = withContext(ProviderReadingDiagnosticScope(target, titleRef, "en")) {
            gateway.lookup(id, ProviderReadingLookupRequest(titles = listOf("Example"), requestedLanguage = "en"))
        }
        (result is ProviderCallResult.Success) shouldBe true
        events.map { it.name } shouldBe listOf(
            DiagnosticEventName.MANGAALL_ROUTER_INVOCATION,
            DiagnosticEventName.MANGAALL_ROUTER_PROGRESS,
            DiagnosticEventName.MANGAALL_ROUTER_INVOCATION,
        )
        events.map { it.operationId }.distinct().size shouldBe 1
        val bridges = events.filter { it.name == DiagnosticEventName.MANGAALL_ROUTER_INVOCATION }
        bridges.map { it.outcome } shouldBe listOf(DiagnosticOutcome.STARTED, DiagnosticOutcome.SUCCEEDED)
        bridges.all { it.parentOperationId == target } shouldBe true
        bridges.all { it.attributes["canonical_title_ref"] == DiagnosticAttributeValue.Text(titleRef) } shouldBe true
        bridges.forEach { (StructuredDiagnosticSanitizer.sanitize(it) != null) shouldBe true }
    }

    private fun gateway(
        lifecycle: ProviderLifecycleStatus = ProviderLifecycleStatus.ENABLED,
        providerIdOverride: ProviderId = providerId,
        packageOverride: ActiveProviderScriptPackage = activePackage,
        descriptorOverride: ProviderDescriptor? = null,
        managedResources: ProviderManagedResourceResolver = ProviderManagedResourceResolver.DenyAll,
        enabledCapabilities: Set<ProviderCapabilityRef>? = null,
        enabledCapabilitiesProvider: (() -> Set<ProviderCapabilityRef>)? = null,
        diagnostics: StructuredDiagnosticRecorder = NoOpStructuredDiagnosticRecorder,
        runtimeLimits: ProviderRuntimeLimitsDto = ProviderRuntimeLimitsDto(),
        hasMangaFireV2MaterialSource: Boolean = false,
        invoke: suspend (
            ProviderRuntimeInvocationRequest,
            ByteArray,
            String,
            ProviderHostInvocationPolicy,
        ) -> ProviderRuntimeInvocationResponse,
    ): ScriptProviderReadingGateway {
        val descriptor = descriptorOverride ?: ProviderDescriptor(
            id = providerIdOverride,
            name = "Example Reader",
            version = ProviderVersion("1.0.0", 1),
            origin = ProviderOrigin.Repository("repo.example"),
            runtime = ProviderRuntimeKind.SCRIPT,
            capabilities = setOf(
                ProviderCapabilities.ReadingLookupV1,
                ProviderCapabilities.ReadingChaptersV1,
                ProviderCapabilities.ReadingPagesV1,
            ),
            permissions = ProviderPermissionSet(),
            settings = emptyList(),
            contentLanguages = setOf("en"),
        )
        val registry = DefaultProviderRegistry(
            registrations = {
                listOf(
                    ProviderRegistration(
                        descriptor = descriptor,
                        lifecycleStatus = lifecycle,
                        configurationFingerprint = "config-v1",
                        enabledCapabilities =
                        enabledCapabilitiesProvider?.invoke() ?: enabledCapabilities ?: descriptor.capabilities,
                    ),
                )
            },
        )
        return ScriptProviderReadingGateway(
            registry = registry,
            packageSource = ActiveProviderScriptPackageSource { requested ->
                if (requested == providerIdOverride) packageOverride else null
            },
            invokePackage = ProviderPackageCapabilityInvoker { request, bytes, input, policy ->
                invoke(request, bytes, input, policy)
            },
            limits = runtimeLimits,
            invocationIdFactory = { "reading-test" },
            managedResources = managedResources,
            diagnostics = diagnostics,
            hasMangaFireV2MaterialSource = hasMangaFireV2MaterialSource,
        )
    }
}
