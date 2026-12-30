package eu.kanade.tachiyomi.provider.reading

import eu.kanade.tachiyomi.provider.runtime.ProviderHostInvocationPolicy
import eu.kanade.tachiyomi.provider.runtime.ProviderRuntimeClient
import eu.kanade.tachiyomi.provider.runtime.mangaAllInvocationDiagnosticId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.provider.packageformat.ParsedProviderPackage
import tachiyomi.core.provider.packageformat.ProviderPackageParser
import tachiyomi.core.provider.runtime.MangaAllLookupBudget
import tachiyomi.core.provider.runtime.MangaAllPagesBudget
import tachiyomi.core.provider.runtime.ProviderHostModule
import tachiyomi.core.provider.runtime.ProviderNetworkPolicy
import tachiyomi.core.provider.runtime.ProviderRuntimeFailureCode
import tachiyomi.core.provider.runtime.ProviderRuntimeInvocationRequest
import tachiyomi.core.provider.runtime.ProviderRuntimeInvocationResponse
import tachiyomi.core.provider.runtime.ProviderRuntimeLimitsDto
import tachiyomi.core.provider.runtime.ProviderRuntimeProtocol
import tachiyomi.core.provider.supplychain.ProviderArtifactStore
import tachiyomi.core.provider.supplychain.sha256Hex
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderMalformedResultStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderPageFailureStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilityRef
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderOrigin
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration
import tachiyomi.domain.tsuzuki.provider.ProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderRuntimeKind
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllNativeChapterCoverage
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllReadingIdentity
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterObservation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderError
import tachiyomi.domain.tsuzuki.provider.reading.ProviderErrorCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderLookupFailureCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderManagedFileFormat
import tachiyomi.domain.tsuzuki.provider.reading.ProviderManagedResourceRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderManagedResourceResolver
import tachiyomi.domain.tsuzuki.provider.reading.ProviderPage
import tachiyomi.domain.tsuzuki.provider.reading.ProviderPageRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingAccessPreflight
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingChaptersRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingDelivery
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingDiagnosticScope
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingGateway
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingLookupRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingPagesRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingSourceAccessBlockReason
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkCandidate
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkDetailOutcome
import tachiyomi.domain.tsuzuki.provider.reading.toProviderError
import java.util.UUID
import kotlin.coroutines.coroutineContext

data class ActiveProviderScriptPackage(
    val repositoryId: String,
    val versionCode: Long,
    val bytes: ByteArray,
    val parsed: ParsedProviderPackage,
    /** Populated only by StoredProviderScriptPackageSource from the verified installation ledger. */
    val installedArtifactSha256: String? = null,
    val repositoryTrustAnchorSha256: String? = null,
)

fun interface ActiveProviderScriptPackageSource {
    suspend fun get(providerId: ProviderId): ActiveProviderScriptPackage?
}

class StoredProviderScriptPackageSource(
    private val artifactStore: ProviderArtifactStore,
    private val parser: ProviderPackageParser = ProviderPackageParser(),
) : ActiveProviderScriptPackageSource {

    override suspend fun get(providerId: ProviderId): ActiveProviderScriptPackage? {
        val stored = artifactStore.current(providerId.value) ?: return null
        if (stored.revoked || stored.providerId != providerId.value) return null

        // The store's ledger was created by index-signature + artifact-digest
        // verification at installation. Recheck the *actual* bytes, then
        // reject a concurrent update, rollback or revocation during this read.
        val bytes = artifactStore.readCurrentArtifact(providerId.value)
        val again = artifactStore.current(providerId.value) ?: return null
        if (stored != again || sha256Hex(bytes) != stored.sha256) return null
        val parsed = parser.parse(bytes)
        if (
            parsed.manifest.id != providerId.value ||
            parsed.manifest.version.code != stored.versionCode
        ) {
            return null
        }

        return ActiveProviderScriptPackage(
            repositoryId = stored.repositoryId,
            versionCode = stored.versionCode,
            bytes = bytes,
            parsed = parsed,
            installedArtifactSha256 = stored.sha256,
            repositoryTrustAnchorSha256 = stored.repositoryTrustAnchorSha256,
        )
    }
}

fun interface ProviderPackageCapabilityInvoker {
    suspend fun invoke(
        request: ProviderRuntimeInvocationRequest,
        packageBytes: ByteArray,
        inputJson: String,
        hostPolicy: ProviderHostInvocationPolicy,
    ): ProviderRuntimeInvocationResponse
}

class ScriptProviderReadingGateway internal constructor(
    private val registry: ProviderRegistry,
    private val packageSource: ActiveProviderScriptPackageSource,
    private val invokePackage: ProviderPackageCapabilityInvoker,
    private val limits: ProviderRuntimeLimitsDto = ProviderRuntimeLimitsDto(),
    private val invocationIdFactory: () -> String = { "reading:${UUID.randomUUID()}" },
    private val managedResources: ProviderManagedResourceResolver = ProviderManagedResourceResolver.DenyAll,
    private val enableExperimentalMangaAllV2: Boolean = false,
    /** Test-only; the public production constructor NEVER enables unsigned archives. */
    private val allowUnsignedMangaAllV2Fixtures: Boolean = false,
    private val diagnostics: StructuredDiagnosticRecorder = NoOpStructuredDiagnosticRecorder,
    private val hasMangaFireV2MaterialSource: Boolean = false,
) : ProviderReadingGateway, ProviderReadingAccessPreflight {

    constructor(
        registry: ProviderRegistry,
        packageSource: ActiveProviderScriptPackageSource,
        runtimeClient: ProviderRuntimeClient,
        limits: ProviderRuntimeLimitsDto = ProviderRuntimeLimitsDto(),
        managedResources: ProviderManagedResourceResolver = ProviderManagedResourceResolver.DenyAll,
        enableExperimentalMangaAllV2: Boolean = false,
        diagnostics: StructuredDiagnosticRecorder = NoOpStructuredDiagnosticRecorder,
    ) : this(
        registry = registry,
        packageSource = packageSource,
        invokePackage = ProviderPackageCapabilityInvoker(runtimeClient::invokePackage),
        limits = limits,
        managedResources = managedResources,
        enableExperimentalMangaAllV2 = enableExperimentalMangaAllV2,
        diagnostics = diagnostics,
        hasMangaFireV2MaterialSource = runtimeClient.hasMangaFireV2MaterialSource,
    )

    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
        ignoreUnknownKeys = false
    }

    override fun sourceAccessBlockReason(
        binding: ProviderBindingRef,
        artifactVersionCode: Long,
    ): ProviderReadingSourceAccessBlockReason? =
        if (!hasMangaFireV2MaterialSource &&
            artifactVersionCode in 19L..21L &&
            MangaAllReadingIdentity.sourceId(binding) == "mangafire" &&
            MangaAllReadingIdentity.supportsRequestedLanguage(binding, artifactVersionCode)
        ) {
            ProviderReadingSourceAccessBlockReason.ACCESS_PREREQUISITE_MISSING
        } else {
            null
        }

    override suspend fun supportsNativeChapterCoverage(
        binding: ProviderBindingRef,
        artifactVersionCode: Long,
    ): Boolean = MangaAllNativeChapterCoverage.supports(artifactVersionCode, binding) &&
        supportsNativeMangaDotCoverage(binding.providerId, binding.facetId, artifactVersionCode)

    override suspend fun supportsNativeMangaDotCoverage(
        providerId: ProviderId,
        facetId: String?,
        artifactVersionCode: Long,
    ): Boolean {
        if (providerId.value != MANGAALL_PROVIDER_ID ||
            !MangaAllNativeChapterCoverage.supportsFacet(artifactVersionCode, facetId) ||
            packageSource !is StoredProviderScriptPackageSource
        ) {
            return false
        }
        registry.awaitReady()
        val registration = registry.registration(providerId) ?: return false
        val capability = tachiyomi.domain.tsuzuki.provider.ProviderCapabilities.ReadingChaptersV1
        if (registration.lifecycleStatus != ProviderLifecycleStatus.ENABLED ||
            registration.descriptor.runtime != ProviderRuntimeKind.SCRIPT ||
            registration.descriptor.version.code != artifactVersionCode ||
            capability !in registration.enabledCapabilities ||
            capability !in registration.descriptor.capabilities ||
            registration.facets.none { it.facetId == facetId }
        ) {
            return false
        }
        return try {
            val active = packageSource.get(providerId) ?: return false
            if (!matchesRegistration(registration, active, capability) ||
                active.repositoryId != MANGAALL_TRUSTED_REPOSITORY ||
                active.repositoryTrustAnchorSha256 != MANGAALL_TRUST_ANCHOR_SHA256 ||
                active.installedArtifactSha256 != sha256Hex(active.bytes)
            ) {
                return false
            }
            val policy = ProviderHostInvocationPolicy.fromManifest(
                manifest = active.parsed.manifest,
                invocationId = invocationIdFactory(),
            ).enableMangaAllCode20And21(active.parsed.manifest).forCapability(capability.id)
            ProviderHostModule.MANGAALL_CHAPTER_SNAPSHOT in policy.allowedHostModules() &&
                facetId in policy.mangaAllChapterSnapshotLanguages &&
                registry.registration(providerId) == registration
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    override suspend fun lookup(
        providerId: ProviderId,
        request: ProviderReadingLookupRequest,
    ): ProviderCallResult<ProviderPage<ProviderWorkCandidate>> =
        call(
            providerId = providerId,
            capability = tachiyomi.domain.tsuzuki.provider.ProviderCapabilities.ReadingLookupV1,
            inputJson = json.encodeToString(
                LookupRequestDto(
                    titles = request.titles,
                    cursor = request.cursor?.value,
                    coverageEvidenceVersion = request.coverageEvidenceVersion,
                    requestedLanguage = request.requestedLanguage,
                    titleSamples = providerId.value == MANGAALL_PROVIDER_ID && diagnostics.detailedCaptureActive,
                    diagnosticTitleVariants = request.diagnosticTitleVariants.takeIf {
                        providerId.value == MANGAALL_PROVIDER_ID && diagnostics.detailedCaptureActive
                    }.orEmpty(),
                ),
            ),
            initialLookupPage = request.cursor == null,
        ) { value, active ->
            val decoded = json.decodeFromString<LookupPageDto>(value)
            if (decoded.lookupFailureCode != null) {
                require(decoded.items.isEmpty() && decoded.nextCursor == null) {
                    "Source failure cannot carry successful candidates"
                }
                require(decoded.lookupHttpStatus == null || decoded.lookupHttpStatus in 100..599)
                require(
                    decoded.lookupFailureReason == null ||
                        decoded.lookupFailureReason in LOOKUP_FAILURE_REASONS,
                )
                throw SourceLookupFailure(
                    ProviderLookupFailureCode.valueOf(decoded.lookupFailureCode),
                    decoded.lookupHttpStatus,
                )
            }
            require(decoded.lookupHttpStatus == null) { "HTTP status requires a source lookup failure" }
            ProviderPage(
                items = decoded.items.map { item ->
                    item.url?.let { validateResultUrl(active, it, browserAllowed = true) }
                    ProviderWorkCandidate(
                        externalWorkId = item.externalWorkId,
                        title = item.title,
                        aliases = item.aliases,
                        url = item.url,
                        language = item.language,
                        chapterCount = item.chapterCount,
                        authors = item.authors,
                        coverageOutcome = item.coverageOutcome?.let(
                            tachiyomi.domain.tsuzuki.provider.reading.ProviderCoverageOutcome::valueOf,
                        ),
                        coverageObservedCount = item.coverageObservedCount,
                        coverageMinMilli = item.coverageMinMilli,
                        coverageMaxMilli = item.coverageMaxMilli,
                        coverageHasMore = item.coverageHasMore,
                        detailOutcome = item.detailOutcome?.let(ProviderWorkDetailOutcome::valueOf),
                        detailHttpStatus = item.detailHttpStatus,
                    )
                },
                nextCursor = decoded.nextCursor?.let(::ProviderCursor),
            )
        }

    /**
     * EXPERIMENTAL / not wired into the production ProviderReadingGateway.
     * Never invoke V2 against code8 or an unverified repository identity.
     * A V2 response is read-only diagnostic evidence, not ProviderPage items,
     * chapter binding or an authorized Reader source.
     */
    internal suspend fun lookupMangaAllV2ReadOnly(
        providerId: ProviderId,
        request: ProviderReadingLookupRequest,
    ): ProviderCallResult<MangaAllLookupV2ReadOnlyDiagnostics.ReadOnlyAudit> {
        if (
            !enableExperimentalMangaAllV2 ||
            providerId.value != MANGAALL_PROVIDER_ID ||
            request.requestedLanguage != "en"
        ) {
            return unavailable()
        }
        return call(
            providerId = providerId,
            capability = tachiyomi.domain.tsuzuki.provider.ProviderCapabilities.ReadingLookupV1,
            inputJson = json.encodeToString(
                LookupRequestDto(
                    titles = request.titles,
                    cursor = request.cursor?.value,
                    diagnosticsVersion = 2,
                    requestedLanguage = request.requestedLanguage,
                ),
            ),
            packageGate = { active -> mangaAllV2HostProvenance(active) != null },
            recheckPackageAfterInvocation = true,
        ) { value, active ->
            val provenance = mangaAllV2HostProvenance(active)
                ?: error("MangaAll signed-version provenance lost before decoding")
            val declaredContract = when (provenance.classification) {
                MangaAllLookupV2ReadOnlyDiagnostics.HostProvenance.Classification.SIGNED_INSTALLATION ->
                    "V2_READONLY_OBSERVATION"
                MangaAllLookupV2ReadOnlyDiagnostics.HostProvenance.Classification.UNSIGNED_TEST_FIXTURE ->
                    "UNSIGNED_CANDIDATE_NOT_LIVE"
            }
            MangaAllLookupV2ReadOnlyDiagnostics.decodeReadOnly(value, declaredContract)
                ?.copy(hostProvenance = provenance)
                ?: error("Malformed or unauthorized MangaAll V2 diagnostic envelope")
        }
    }

    /**
     * Only the installed artifact ledger can establish signed-package origin.
     * An untrusted JS response declaring "signed" is never sufficient.
     * Even SIGNED_INSTALLATION means package identity, NOT editorial authority,
     * complete source availability or permission to read CDN images.
     */
    private fun mangaAllV2HostProvenance(
        active: ActiveProviderScriptPackage,
    ): MangaAllLookupV2ReadOnlyDiagnostics.HostProvenance? {
        // Only independently reviewed release generations are eligible.
        // Development code10 and any later code11+ remain ineligible.
        // An eligible version alone is NEVER sufficient to establish trust:
        // all signed-installation checks below remain mandatory.
        val releaseName = when (active.versionCode) {
            9L -> "0.5.4"
            10L -> "0.5.5"
            else -> return null
        }
        if (
            active.repositoryId != MANGAALL_TRUSTED_REPOSITORY ||
            active.parsed.manifest.id != MANGAALL_PROVIDER_ID ||
            active.parsed.manifest.version.code != active.versionCode
        ) {
            return null
        }
        val digest = sha256Hex(active.bytes)
        val signed = packageSource is StoredProviderScriptPackageSource &&
            active.installedArtifactSha256 == digest &&
            active.repositoryTrustAnchorSha256 == MANGAALL_TRUST_ANCHOR_SHA256 &&
            active.parsed.manifest.version.name == releaseName
        // Historical unsigned code9 fixture only. Code10 can NEVER qualify
        // from an unsigned test package, even with experimental opt-in.
        val fixture = active.versionCode == 9L &&
            allowUnsignedMangaAllV2Fixtures &&
            packageSource !is StoredProviderScriptPackageSource &&
            active.installedArtifactSha256 == null &&
            active.repositoryTrustAnchorSha256 == null &&
            active.parsed.manifest.version.name == "0.5.4-dev-unsigned"
        if (!signed && !fixture) return null
        return MangaAllLookupV2ReadOnlyDiagnostics.HostProvenance(
            classification = if (signed) {
                MangaAllLookupV2ReadOnlyDiagnostics.HostProvenance.Classification.SIGNED_INSTALLATION
            } else {
                MangaAllLookupV2ReadOnlyDiagnostics.HostProvenance.Classification.UNSIGNED_TEST_FIXTURE
            },
            repositoryId = active.repositoryId,
            versionCode = active.versionCode,
            artifactSha256 = digest,
            trustAnchorSha256 = if (signed) active.repositoryTrustAnchorSha256 else null,
        )
    }

    /**
     * EXPERIMENTAL: collect one title's V2 read-only evidence through the
     * same installed-package/runtime checks as each individual lookup.
     * Cross-page results remain diagnostic, never Reader authorization.
     */
    internal suspend fun auditMangaAllV2ReadOnly(
        providerId: ProviderId,
        request: ProviderReadingLookupRequest,
    ): ProviderCallResult<MangaAllLookupV2ReadOnlyCursorAccumulator.Snapshot> {
        if (request.titles.size != 1 || request.cursor != null || request.requestedLanguage != "en") {
            return malformed()
        }
        val accumulator = MangaAllLookupV2ReadOnlyCursorAccumulator()
        var cursor: String? = null
        repeat(8) {
            val result = lookupMangaAllV2ReadOnly(
                providerId,
                request.copy(cursor = cursor?.let(::ProviderCursor)),
            )
            when (result) {
                is ProviderCallResult.Failure -> return result
                is ProviderCallResult.Success -> {
                    val page = accumulator.acceptValidated(result.value, cursor)
                        ?: return malformed()
                    if (page.nextCursor == null) return ProviderCallResult.Success(page)
                    cursor = page.nextCursor
                }
            }
        }
        return malformed()
    }

    override suspend fun chapters(
        providerId: ProviderId,
        request: ProviderReadingChaptersRequest,
    ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
        if (request.binding.providerId != providerId) {
            return malformed()
        }

        return call(
            providerId = providerId,
            capability = tachiyomi.domain.tsuzuki.provider.ProviderCapabilities.ReadingChaptersV1,
            inputJson = json.encodeToString(
                ChaptersRequestDto(
                    binding = request.binding.toDto(),
                    cursor = request.cursor?.value,
                ),
            ),
            packageGate = { active -> supportsActiveFacet(request.binding, active.versionCode) },
            accessPreflightBinding = request.binding,
            nativeChapterStart = request.cursor == null &&
                request.binding.facetId in setOf("en", "pt-br", "pt", "es") &&
                request.binding.externalWorkId.matches(Regex("mangadot:[1-9][0-9]{0,15}")),
        ) { value, _ ->
            val decoded = json.decodeFromString<ChaptersPageDto>(value)
            ProviderPage(
                items = decoded.items.map { item ->
                    ProviderChapterObservation(
                        providerChapterId = item.providerChapterId,
                        rawLabel = item.rawLabel,
                        rawNumber = item.rawNumber,
                        volume = item.volume,
                        title = item.title,
                        language = item.language,
                        scanlationGroup = item.scanlationGroup,
                        releaseDateMillis = item.releaseDateMillis,
                    )
                },
                nextCursor = decoded.nextCursor?.let(::ProviderCursor),
            )
        }
    }

    override suspend fun pages(
        providerId: ProviderId,
        request: ProviderReadingPagesRequest,
    ): ProviderCallResult<ProviderReadingDelivery> {
        if (request.binding.providerId != providerId) {
            return malformed()
        }

        val result = call<ProviderReadingDelivery>(
            providerId = providerId,
            capability = tachiyomi.domain.tsuzuki.provider.ProviderCapabilities.ReadingPagesV1,
            inputJson = json.encodeToString(
                PagesRequestDto(
                    binding = request.binding.toDto(),
                    providerChapterId = request.providerChapterId,
                    diagnosticsVersion = 2,
                    chapterIdStored = true,
                ),
            ),
            packageGate = { active -> supportsActiveFacet(request.binding, active.versionCode) },
            accessPreflightBinding = request.binding,
        ) { value, active ->
            val decoded = json.decodeFromString<PagesResultDto>(value)
            when (decoded.type) {
                PAGE_FAILURE_TYPE -> {
                    if (decoded.pages.isNotEmpty() || decoded.resource != null || decoded.format != null) {
                        error("Provider page failure contains unexpected delivery")
                    }
                    val stage = DiagnosticProviderPageFailureStage.valueOf(
                        decoded.pageFailureStage ?: error("Provider page failure has no stage"),
                    )
                    require(!stage.name.startsWith("READER_404_"))
                    throw SourcePageFailure(stage)
                }
                PAGE_LIST_TYPE -> {
                    if (decoded.pageFailureStage != null) {
                        error("Provider page list contains unrelated failure stage")
                    }
                    if (decoded.pages.isEmpty()) {
                        error("Provider page list is empty")
                    }
                    val network = active.parsed.manifest.permissions.network
                        ?: error("Provider returned page URLs without network permission authority")
                    if (network.origins.isEmpty()) {
                        error("Provider returned page URLs without allowed network origins")
                    }
                    ProviderReadingDelivery.PageList(
                        pages = decoded.pages.map { page ->
                            // A CDN outside the Provider's signed permission
                            // allowlist is a policy failure, not malformed JSON.
                            try {
                                validateResultUrl(active, page.url, browserAllowed = false)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Throwable) {
                                throw PageOriginPolicyFailure()
                            }
                            ProviderPageRequest(
                                url = page.url,
                                headers = page.headers,
                                allowedOrigins = network.origins,
                                allowLocalNetwork = network.localNetwork,
                            )
                        },
                    )
                }
                MANAGED_FILE_TYPE -> {
                    if (decoded.pageFailureStage != null) {
                        error("Provider managed file contains unrelated failure stage")
                    }
                    val resource = ProviderManagedResourceRef(
                        decoded.resource ?: error("Managed Provider file is missing resource token"),
                    )
                    val format = ProviderManagedFileFormat.valueOf(
                        decoded.format?.uppercase()
                            ?: error("Managed Provider file is missing format"),
                    )
                    if (managedResources.resolve(providerId, resource, format) == null) {
                        error("Managed Provider file is not owned by this Provider")
                    }
                    ProviderReadingDelivery.ManagedFile(
                        resource = resource,
                        format = format,
                    )
                }
                else -> error("Unknown Provider reading delivery type")
            }
        }
        if (result !is ProviderCallResult.Failure ||
            result.error.pageFailureStage != DiagnosticProviderPageFailureStage.STALE_CHAPTER_MAPPING ||
            providerId.value != MANGAALL_PROVIDER_ID ||
            MangaAllReadingIdentity.sourceId(request.binding) != "mangafire" ||
            !request.providerChapterId.startsWith("mangafire:")
        ) {
            return result
        }
        val stage = checkFireInventory(request) { chapters(providerId, it) }
        return ProviderCallResult.Failure(result.error.copy(pageFailureStage = stage))
    }

    private fun supportsActiveFacet(ref: ProviderBindingRef, versionCode: Long): Boolean =
        ref.providerId.value != MANGAALL_PROVIDER_ID ||
            MangaAllReadingIdentity.supportsRequestedLanguage(ref, versionCode)

    private suspend fun <T> call(
        providerId: ProviderId,
        capability: ProviderCapabilityRef,
        inputJson: String,
        packageGate: (ActiveProviderScriptPackage) -> Boolean = { true },
        accessPreflightBinding: ProviderBindingRef? = null,
        recheckPackageAfterInvocation: Boolean = false,
        nativeChapterStart: Boolean = false,
        initialLookupPage: Boolean = false,
        decode: (String, ActiveProviderScriptPackage) -> T,
    ): ProviderCallResult<T> {
        registry.awaitReady()
        val registration = registry.registration(providerId)
            ?: return unavailable()
        if (
            registration.lifecycleStatus != ProviderLifecycleStatus.ENABLED ||
            registration.descriptor.runtime != ProviderRuntimeKind.SCRIPT ||
            capability !in registration.enabledCapabilities ||
            capability !in registration.descriptor.capabilities
        ) {
            return unavailable()
        }

        val active = try {
            packageSource.get(providerId)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            return unavailable(retryable = true)
        } ?: return unavailable()

        if (!matchesRegistration(registration, active, capability) || !packageGate(active)) {
            return unavailable()
        }
        accessPreflightBinding?.let { binding ->
            sourceAccessBlockReason(binding, active.versionCode)?.let { reason ->
                return ProviderCallResult.Failure(reason.toProviderError())
            }
        }

        val invocationId = invocationIdFactory()
        val hostPolicy = try {
            ProviderHostInvocationPolicy.fromManifest(
                manifest = active.parsed.manifest,
                invocationId = invocationId,
            ).enableMangaAllCode20And21(active.parsed.manifest).forCapability(capability.id)
        } catch (_: Throwable) {
            return malformed()
        }

        // The code11 native MangaDot snapshot start includes bounded Host HTTP
        // parsing and private storage. Give only this explicitly permissioned
        // initial page a small grace within the collector's seven-second budget.
        // Continuations, signed code10, other sources and custom limits stay unchanged.
        val invocationLimits = if (
            nativeChapterStart &&
            providerId.value == "app.tsuzuki.mangaall" &&
            active.versionCode in 11L..21L &&
            ProviderHostModule.MANGAALL_CHAPTER_SNAPSHOT in hostPolicy.allowedHostModules() &&
            limits == ProviderRuntimeLimitsDto()
        ) {
            limits.copy(wallClockTimeoutMs = 6_500L, jsExecutionTimeoutMs = 6_000L)
        } else {
            val lookupLimits = MangaAllLookupBudget.runtimeLimits(
                providerId.value,
                active.versionCode,
                capability.id,
                limits,
                initialPage = initialLookupPage,
            )
            MangaAllPagesBudget.runtimeLimits(
                providerId.value,
                active.versionCode,
                capability.id,
                capability.version,
                lookupLimits,
            )
        }
        val runtimeRequest = try {
            ProviderRuntimeInvocationRequest(
                protocolVersion = ProviderRuntimeProtocol.VERSION,
                invocationId = invocationId,
                providerId = providerId.value,
                artifactVersionCode = active.versionCode,
                capabilityId = capability.id,
                capabilityVersion = capability.version,
                configurationFingerprint = registration.configurationFingerprint,
                fileName = active.parsed.manifest.entrypoint,
                hostModules = hostPolicy.allowedHostModules(),
                limits = invocationLimits,
            )
        } catch (_: Throwable) {
            return malformed()
        }

        val diagnosticScope = coroutineContext[ProviderReadingDiagnosticScope]
        val invocationStarted = System.nanoTime()
        traceInvocation(
            providerId,
            capability,
            invocationId,
            diagnosticScope,
            DiagnosticOutcome.STARTED,
            chapterIdMarker = chapterIdMarker(capability.id, inputJson),
        )
        val response = try {
            invokePackage.invoke(
                request = runtimeRequest,
                packageBytes = active.bytes,
                inputJson = inputJson,
                hostPolicy = hostPolicy,
            )
        } catch (error: CancellationException) {
            traceInvocation(
                providerId,
                capability,
                invocationId,
                diagnosticScope,
                if (error is kotlinx.coroutines.TimeoutCancellationException) {
                    DiagnosticOutcome.TIMEOUT
                } else {
                    DiagnosticOutcome.CANCELLED
                },
                invocationStarted,
            )
            throw error
        } catch (_: Throwable) {
            traceInvocation(
                providerId,
                capability,
                invocationId,
                diagnosticScope,
                DiagnosticOutcome.FAILED,
                invocationStarted,
            )
            return unavailable(retryable = true)
        }
        traceInvocation(
            providerId,
            capability,
            invocationId,
            diagnosticScope,
            if (response.failure == null) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.FAILED,
            invocationStarted,
        )

        // Invocations cross an isolated process boundary and can finish after
        // a capability is revoked or its package is replaced. Never publish
        // a result issued under a stale registration/permission snapshot.
        if (registry.registration(providerId) != registration) {
            return unavailable()
        }
        if (recheckPackageAfterInvocation) {
            // Same package SHA and origin must still be active AFTER QuickJS:
            // revocation/replacement must not yield a successful audit.
            val stillActive = try {
                packageSource.get(providerId)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
            if (
                stillActive == null ||
                !matchesRegistration(registration, stillActive, capability) ||
                mangaAllV2HostProvenance(stillActive) != mangaAllV2HostProvenance(active)
            ) {
                return unavailable()
            }
        }

        response.failure?.let { failure ->
            return failure.toProviderFailure()
        }

        val value = response.value ?: return malformed(DiagnosticProviderMalformedResultStage.EMPTY_VALUE)
        return try {
            ProviderCallResult.Success(decode(value, active))
        } catch (error: CancellationException) {
            throw error
        } catch (_: PageOriginPolicyFailure) {
            failure(ProviderErrorCode.NETWORK_POLICY, retryable = false)
        } catch (error: SourcePageFailure) {
            ProviderCallResult.Failure(
                ProviderError(
                    code = ProviderErrorCode.SOURCE_READ_ERROR,
                    retryable = false,
                    pageFailureStage = error.stage,
                ),
            )
        } catch (error: SourceLookupFailure) {
            ProviderCallResult.Failure(
                ProviderError(
                    code = ProviderErrorCode.SOURCE_READ_ERROR,
                    retryable = error.kind == ProviderLookupFailureCode.CHALLENGE_BLOCKED ||
                        (
                            error.kind == ProviderLookupFailureCode.HTTP_ERROR &&
                                error.httpStatus?.let { it in 500..599 } == true
                            ),
                    sourceFailureCode = error.kind,
                    httpStatus = error.httpStatus,
                ),
            )
        } catch (_: SerializationException) {
            malformed(DiagnosticProviderMalformedResultStage.SCHEMA_DECODE)
        } catch (_: Throwable) {
            malformed(DiagnosticProviderMalformedResultStage.CONTRACT_VALIDATION)
        }
    }

    /** Bridge between the host-owned target and source telemetry from the isolated invocation. */
    private fun traceInvocation(
        providerId: ProviderId,
        capability: ProviderCapabilityRef,
        invocationId: String,
        scope: ProviderReadingDiagnosticScope?,
        outcome: DiagnosticOutcome,
        startedNanos: Long? = null,
        chapterIdMarker: ChapterIdMarker? = null,
    ) {
        if (providerId.value != MANGAALL_PROVIDER_ID || !diagnostics.detailedCaptureActive) return
        val stage = when (capability.id) {
            "reading.lookup" -> DiagnosticStage.LOOKUP
            "reading.chapters" -> DiagnosticStage.READ
            "reading.pages" -> DiagnosticStage.READER
            else -> return
        }
        runCatching {
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = System.currentTimeMillis(),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = DiagnosticEventName.MANGAALL_ROUTER_INVOCATION,
                    sessionId = diagnostics.sessionId,
                    operationId = mangaAllInvocationDiagnosticId(invocationId),
                    parentOperationId = scope?.targetOperationId,
                    stage = stage,
                    outcome = outcome,
                    durationMillis = startedNanos?.let {
                        ((System.nanoTime() - it) / 1_000_000L).coerceIn(0L, 86_400_000L)
                    },
                    attributes = buildMap {
                        put("provider_id", DiagnosticAttributeValue.Text(providerId.value))
                        scope?.canonicalTitleRef?.let { put("canonical_title_ref", DiagnosticAttributeValue.Text(it)) }
                        scope?.requestedLanguage?.let { put("requested_language", DiagnosticAttributeValue.Text(it)) }
                        chapterIdMarker?.let { marker ->
                            put("chapter_id_kind", DiagnosticAttributeValue.Text(marker.kind))
                            put("chapter_id_length", DiagnosticAttributeValue.Number(marker.length))
                            put("chapter_id_stored", DiagnosticAttributeValue.Flag(marker.stored))
                        }
                    },
                ),
            )
        }
    }

    private fun ProviderHostInvocationPolicy.enableMangaAllCode20And21(
        manifest: tachiyomi.core.provider.packageformat.ProviderScriptManifest,
    ): ProviderHostInvocationPolicy {
        if (manifest.id != "app.tsuzuki.mangaall" || manifest.version.code !in 20L..21L || manifest.minHostApi < 2) {
            return this
        }
        val network = manifest.permissions.network
        val fire = network?.localNetwork == false && "https://mangafire.to" in network.origins
        val snapshot = manifest.permissions.mangaAllChapterSnapshot.enabled &&
            network?.localNetwork == false &&
            "https://mangadot.net" in network.origins
        return copy(
            mangaFireV2Enabled = fire,
            mangaAllChapterSnapshotEnabled = snapshot,
            mangaAllChapterSnapshotLanguages = if (snapshot) {
                manifest.contentLanguages.intersect(setOf("en", "pt-br", "pt", "es"))
            } else {
                emptySet()
            },
        )
    }

    private data class ChapterIdMarker(val kind: String, val length: Long, val stored: Boolean)

    private fun chapterIdMarker(capabilityId: String, inputJson: String): ChapterIdMarker? {
        if (capabilityId != "reading.pages") return null
        val chapterId = runCatching {
            json.decodeFromString<PagesRequestDto>(inputJson).providerChapterId.substringAfter(':', "")
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return null
        return ChapterIdMarker(
            kind = if (chapterId.all(Char::isDigit)) "numeric" else "token",
            length = chapterId.length.toLong(),
            stored = true,
        )
    }

    private class PageOriginPolicyFailure : RuntimeException()

    private class SourceLookupFailure(
        val kind: ProviderLookupFailureCode,
        val httpStatus: Int?,
    ) : RuntimeException()

    private class SourcePageFailure(
        val stage: DiagnosticProviderPageFailureStage,
    ) : RuntimeException()

    private fun matchesRegistration(
        registration: ProviderRegistration,
        active: ActiveProviderScriptPackage,
        capability: ProviderCapabilityRef,
    ): Boolean {
        val descriptor = registration.descriptor
        val manifest = active.parsed.manifest
        val repository = descriptor.origin as? ProviderOrigin.Repository ?: return false

        return repository.repositoryId == active.repositoryId &&
            descriptor.id.value == manifest.id &&
            descriptor.version.code == active.versionCode &&
            descriptor.version.code == manifest.version.code &&
            descriptor.version.name == manifest.version.name &&
            manifest.capabilities.any {
                it.id == capability.id && it.version == capability.version
            }
    }

    private fun validateResultUrl(
        active: ActiveProviderScriptPackage,
        url: String,
        browserAllowed: Boolean,
    ) {
        val permissions = active.parsed.manifest.permissions
        val origins = buildSet {
            addAll(permissions.network?.origins.orEmpty())
            if (browserAllowed) {
                addAll(permissions.browser?.origins.orEmpty())
            }
        }
        if (origins.isEmpty()) {
            error("Provider returned a URL without matching permission authority")
        }
        ProviderNetworkPolicy(
            allowedOrigins = origins,
            allowLocalNetwork = permissions.network?.localNetwork == true,
        ).validate(url, resolveAddress = false)
    }

    private fun ProviderBindingRef.toDto() = BindingDto(
        providerId = providerId.value,
        facetId = facetId,
        externalWorkId = externalWorkId,
    )

    private fun ProviderRuntimeFailureCode.toProviderFailure(): ProviderCallResult.Failure = when (this) {
        ProviderRuntimeFailureCode.TIMEOUT ->
            failure(ProviderErrorCode.TIMEOUT, retryable = true)
        ProviderRuntimeFailureCode.RUNTIME_DIED ->
            failure(ProviderErrorCode.RUNTIME_DIED, retryable = true)
        ProviderRuntimeFailureCode.RESOURCE_LIMIT ->
            failure(ProviderErrorCode.RESOURCE_LIMIT, retryable = true)
        ProviderRuntimeFailureCode.INVOCATION_CONFLICT ->
            failure(ProviderErrorCode.INVOCATION_CONFLICT, retryable = true)
        ProviderRuntimeFailureCode.MALFORMED_RESULT ->
            malformed(DiagnosticProviderMalformedResultStage.RUNTIME_PAYLOAD)
        ProviderRuntimeFailureCode.CANCELLED ->
            throw CancellationException("Provider reading invocation cancelled")
        ProviderRuntimeFailureCode.HOST_ERROR ->
            failure(ProviderErrorCode.HOST_ERROR, retryable = true)
        ProviderRuntimeFailureCode.SCRIPT_ERROR ->
            failure(ProviderErrorCode.SCRIPT_ERROR, retryable = false)
        ProviderRuntimeFailureCode.PACKAGE_INVALID ->
            failure(ProviderErrorCode.PACKAGE_INVALID, retryable = false)
        ProviderRuntimeFailureCode.MALFORMED_REQUEST ->
            failure(ProviderErrorCode.MALFORMED_REQUEST, retryable = false)
        ProviderRuntimeFailureCode.SOURCE_TOO_LARGE ->
            failure(ProviderErrorCode.SOURCE_TOO_LARGE, retryable = false)
        ProviderRuntimeFailureCode.SOURCE_READ_ERROR ->
            failure(ProviderErrorCode.SOURCE_READ_ERROR, retryable = false)
    }

    private fun unavailable(retryable: Boolean = false) =
        failure(ProviderErrorCode.UNAVAILABLE, retryable)

    private fun malformed(
        stage: DiagnosticProviderMalformedResultStage = DiagnosticProviderMalformedResultStage.CONTRACT_VALIDATION,
    ) = ProviderCallResult.Failure(
        ProviderError(
            code = ProviderErrorCode.MALFORMED_RESULT,
            retryable = false,
            malformedStage = stage,
        ),
    )

    private fun failure(
        code: ProviderErrorCode,
        retryable: Boolean,
    ) = ProviderCallResult.Failure(
        ProviderError(
            code = code,
            retryable = retryable,
        ),
    )

    @Serializable
    internal data class BindingDto(
        val providerId: String,
        val facetId: String? = null,
        val externalWorkId: String,
    )

    @Serializable
    internal data class LookupRequestDto(
        val titles: List<String>,
        val cursor: String? = null,
        /** V1 Provider ignores this; upgraded Provider emits extra diagnostic keys only when requested. */
        val diagnosticsVersion: Int = 1,
        /** Optional editorial evidence; ignored by Providers lacking this extension. */
        val editorialEvidenceVersion: Int = 1,
        val titleSamples: Boolean = false,
        val diagnosticTitleVariants: List<String> = emptyList(),
        val coverageEvidenceVersion: Int? = null,
        val requestedLanguage: String? = null,
    )

    @Serializable
    internal data class ChaptersRequestDto(
        val binding: BindingDto,
        val cursor: String? = null,
    )

    @Serializable
    internal data class PagesRequestDto(
        val binding: BindingDto,
        val providerChapterId: String,
        /** New Providers opt into structured failures only on this Host. */
        val diagnosticsVersion: Int,
        val chapterIdStored: Boolean = false,
    )

    @Serializable
    internal data class LookupPageDto(
        val items: List<WorkCandidateDto>,
        val nextCursor: String? = null,
        val lookupFailureCode: String? = null,
        val lookupHttpStatus: Int? = null,
        val lookupFailureReason: String? = null,
    )

    @Serializable
    internal data class WorkCandidateDto(
        val externalWorkId: String,
        val title: String,
        val aliases: List<String> = emptyList(),
        val url: String? = null,
        val language: String? = null,
        val chapterCount: Int? = null,
        val authors: List<String> = emptyList(),
        val coverageOutcome: String? = null,
        val coverageObservedCount: Int? = null,
        val coverageMinMilli: Int? = null,
        val coverageMaxMilli: Int? = null,
        val coverageHasMore: Boolean? = null,
        val detailOutcome: String? = null,
        val detailHttpStatus: Int? = null,
    )

    @Serializable
    internal data class ChaptersPageDto(
        val items: List<ChapterObservationDto>,
        val nextCursor: String? = null,
    )

    @Serializable
    internal data class ChapterObservationDto(
        val providerChapterId: String,
        val rawLabel: String,
        val rawNumber: Double? = null,
        val volume: Int? = null,
        val title: String? = null,
        val language: String? = null,
        val scanlationGroup: String? = null,
        val releaseDateMillis: Long? = null,
    )

    @Serializable
    internal data class PagesResultDto(
        val type: String,
        val pages: List<PageRequestDto> = emptyList(),
        val resource: String? = null,
        val format: String? = null,
        val pageFailureStage: String? = null,
    )

    @Serializable
    internal data class PageRequestDto(
        val url: String,
        val headers: Map<String, String> = emptyMap(),
    )

    private companion object {
        const val MANGAALL_PROVIDER_ID = "app.tsuzuki.mangaall"
        const val MANGAALL_TRUSTED_REPOSITORY = "app.tsuzuki.providers"

        // Same P-256 repository root must attest either signed code9 or future
        // signed code10. Key rotation and code11+ require an explicit new gate.
        const val MANGAALL_TRUST_ANCHOR_SHA256 =
            "20875348d95649ff0009e329f0d43de1b84ccf8af7966c215d5e0f449e697159"
        const val PAGE_LIST_TYPE = "page_list"
        const val PAGE_FAILURE_TYPE = "page_failure"
        val LOOKUP_FAILURE_REASONS = setOf(
            "INVALID_LAST_PAGE",
            "INVALID_HAS_MORE",
            "SEARCH_SHAPE",
            "MISSING_PAGINATION",
            "PAGINATION_CONFLICT",
            "TITLE_SHAPE",
            "HTTP_NOT_OK",
            "UNSUPPORTED_RESPONSE",
        )
        const val MANAGED_FILE_TYPE = "managed_file"
    }
}

// Compare only observations from this work and facet. Never replace a chapter by display number.
internal suspend fun checkFireInventory(
    request: ProviderReadingPagesRequest,
    fetch: suspend (ProviderReadingChaptersRequest) -> ProviderCallResult<ProviderPage<ProviderChapterObservation>>,
): DiagnosticProviderPageFailureStage {
    val incomplete = DiagnosticProviderPageFailureStage.READER_404_INVENTORY_INCOMPLETE
    return withTimeoutOrNull(3_000L) {
        var cursor: ProviderCursor? = null
        val seen = mutableSetOf<String>()
        var observed = false
        repeat(3) {
            val result = fetch(ProviderReadingChaptersRequest(request.binding, cursor))
            if (result !is ProviderCallResult.Success) return@withTimeoutOrNull incomplete
            for (item in result.value.items) {
                if (item.language != request.binding.facetId ||
                    !item.providerChapterId.startsWith("mangafire:")
                ) {
                    return@withTimeoutOrNull incomplete
                }
                observed = true
                if (item.providerChapterId == request.providerChapterId) {
                    return@withTimeoutOrNull DiagnosticProviderPageFailureStage.READER_404_ID_LISTED
                }
            }
            val next = result.value.nextCursor
                ?: return@withTimeoutOrNull if (observed) {
                    DiagnosticProviderPageFailureStage.READER_404_ID_NOT_LISTED
                } else {
                    incomplete
                }
            if (!seen.add(next.value)) return@withTimeoutOrNull incomplete
            cursor = next
        }
        incomplete
    } ?: incomplete
}
