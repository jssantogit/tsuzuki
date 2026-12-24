package eu.kanade.tachiyomi.provider.runtime

import android.content.Context
import kotlinx.coroutines.runBlocking
import logcat.LogPriority
import okhttp3.OkHttpClient
import tachiyomi.core.provider.packageformat.ProviderScriptManifest
import tachiyomi.core.provider.runtime.BoundedProviderLogHostService
import tachiyomi.core.provider.runtime.DefaultProviderBinaryTransformHostService
import tachiyomi.core.provider.runtime.DefaultProviderCryptoHostService
import tachiyomi.core.provider.runtime.DefaultProviderDomHostService
import tachiyomi.core.provider.runtime.DefaultProviderHttpHostService
import tachiyomi.core.provider.runtime.FileProviderStorageHostService
import tachiyomi.core.provider.runtime.MangaAllFutureSnapshotServiceFactory
import tachiyomi.core.provider.runtime.MangaAllInventoryContinuationCache
import tachiyomi.core.provider.runtime.MangaBallInventoryScope
import tachiyomi.core.provider.runtime.MangaFireV2MaterialSource
import tachiyomi.core.provider.runtime.ProviderBrowserHostService
import tachiyomi.core.provider.runtime.ProviderHostModule
import tachiyomi.core.provider.runtime.ProviderHostServices
import tachiyomi.core.provider.runtime.ProviderHttpDiagnostic
import tachiyomi.core.provider.runtime.ProviderHttpProtocol
import tachiyomi.core.provider.runtime.ProviderHttpResponseTransfer
import tachiyomi.core.provider.runtime.ProviderHttpSessionStore
import tachiyomi.core.provider.runtime.ProviderManagedResourceFormat
import tachiyomi.core.provider.runtime.ProviderNetworkPolicy
import tachiyomi.core.provider.runtime.ProviderP2pAcquireRequest
import tachiyomi.core.provider.runtime.ProviderP2pAcquireResponse
import tachiyomi.core.provider.runtime.ProviderP2pHostService
import tachiyomi.core.provider.runtime.ProviderP2pProtocol
import tachiyomi.core.provider.runtime.ProviderResourceHandle
import tachiyomi.core.provider.runtime.ProviderResourceOwner
import tachiyomi.core.provider.runtime.ProviderResourceStore
import tachiyomi.core.provider.runtime.ProviderRuntimeLimitsDto
import tachiyomi.core.provider.runtime.ScopedProviderSecretsHostService
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ProviderHostInvocationPolicy(
    val providerId: String,
    val invocationId: String,
    val networkOrigins: Set<String> = emptySet(),
    val browserOrigins: Set<String> = emptySet(),
    val allowLocalNetwork: Boolean = false,
    val storageEnabled: Boolean = false,
    /** Only from an explicitly validated future code11 MangaALL manifest. */
    val mangaAllChapterSnapshotEnabled: Boolean = false,
    val allowedSecrets: Set<String> = emptySet(),
    val directP2pEnabled: Boolean = false,
    /** Host-created invocation selection; never serialized to Provider/Binder. */
    val approvedP2pSelection: ProviderP2pAcquireRequest? = null,
    val maxHostOperations: Int = 256,
    val mangaAllChapterSnapshotLanguages: Set<String> =
        if (mangaAllChapterSnapshotEnabled) setOf("en", "pt-br") else emptySet(),
    val mangaFireV2Enabled: Boolean = false,
) {
    init {
        require(PROVIDER_ID.matches(providerId)) { "Provider ID is invalid" }
        require(INVOCATION_ID.matches(invocationId)) { "Provider invocation ID is invalid" }
        require(
            !mangaAllChapterSnapshotEnabled ||
                (
                    providerId == "app.tsuzuki.mangaall" &&
                        "https://mangadot.net" in networkOrigins &&
                        !allowLocalNetwork
                    ),
        ) { "Future MangaALL snapshot permission has an invalid Host scope" }
        require(
            !mangaFireV2Enabled ||
                (
                    providerId == "app.tsuzuki.mangaall" &&
                        "https://mangafire.to" in networkOrigins &&
                        !allowLocalNetwork
                    ),
        ) { "MangaFire v2 invocation has an invalid Host scope" }
        require(mangaAllChapterSnapshotLanguages.all { it in setOf("en", "pt-br", "pt", "es") })
        require(mangaAllChapterSnapshotEnabled || mangaAllChapterSnapshotLanguages.isEmpty())
        require(maxHostOperations in 1..4096) {
            "Provider Host Service operation budget is outside supported bounds"
        }
    }

    /**
     * The future chapter snapshot is an operation-specific privilege, not a
     * general Provider permission. Both normal script execution and the
     * independent production reading gateway must apply this same reduction
     * after inspecting the verified package manifest and before Binder.
     *
     * Never widen an existing false grant for any capability.
     */
    fun forCapability(capabilityId: String): ProviderHostInvocationPolicy {
        val reduced = if (capabilityId == "reading.chapters") {
            this
        } else {
            copy(mangaAllChapterSnapshotEnabled = false, mangaAllChapterSnapshotLanguages = emptySet())
        }
        return if (capabilityId in setOf("reading.lookup", "reading.chapters", "reading.pages")) {
            reduced
        } else {
            reduced.copy(mangaFireV2Enabled = false)
        }
    }

    fun allowedHostModules(): Set<ProviderHostModule> = buildSet {
        add(ProviderHostModule.DOM)
        add(ProviderHostModule.BINARY)
        add(ProviderHostModule.CRYPTO)
        add(ProviderHostModule.IMAGE)
        add(ProviderHostModule.LOG)

        if (networkOrigins.isNotEmpty()) add(ProviderHostModule.HTTP)
        if (directP2pEnabled) add(ProviderHostModule.P2P)
        if (browserOrigins.isNotEmpty()) add(ProviderHostModule.BROWSER)
        if (storageEnabled) add(ProviderHostModule.STORAGE)
        if (mangaAllChapterSnapshotEnabled) add(ProviderHostModule.MANGAALL_CHAPTER_SNAPSHOT)
        if (allowedSecrets.isNotEmpty()) add(ProviderHostModule.SECRETS)
    }

    companion object {
        fun fromManifest(
            manifest: ProviderScriptManifest,
            invocationId: String,
        ): ProviderHostInvocationPolicy =
            ProviderHostInvocationPolicy(
                providerId = manifest.id,
                invocationId = invocationId,
                networkOrigins = manifest.permissions.network?.origins.orEmpty(),
                browserOrigins = manifest.permissions.browser?.origins.orEmpty(),
                allowLocalNetwork = manifest.permissions.network?.localNetwork == true,
                storageEnabled = manifest.permissions.storage.enabled,
                mangaAllChapterSnapshotEnabled =
                manifest.id == "app.tsuzuki.mangaall" &&
                    manifest.version.code in 11L..19L &&
                    manifest.minHostApi >= 2 &&
                    manifest.permissions.mangaAllChapterSnapshot.enabled &&
                    manifest.permissions.network?.localNetwork == false &&
                    "https://mangadot.net" in manifest.permissions.network?.origins.orEmpty(),
                mangaFireV2Enabled =
                manifest.id == "app.tsuzuki.mangaall" &&
                    manifest.version.code == 19L &&
                    manifest.minHostApi >= 2 &&
                    manifest.permissions.network?.localNetwork == false &&
                    "https://mangafire.to" in manifest.permissions.network?.origins.orEmpty(),
                allowedSecrets = manifest.permissions.secrets,
            ).let { policy ->
                if (policy.mangaAllChapterSnapshotEnabled && manifest.version.code in 12L..19L) {
                    policy.copy(
                        mangaAllChapterSnapshotLanguages =
                        manifest.contentLanguages.intersect(setOf("en", "pt-br", "pt", "es")),
                    )
                } else {
                    policy
                }
            }

        private val PROVIDER_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
        private val INVOCATION_ID = Regex("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
    }
}

class ProviderHostInvocationFactory(
    context: Context,
    private val storageRoot: File = File(context.filesDir, "provider-storage"),
    private val secretResolver: suspend (providerId: String, key: String) -> String? = { _, _ -> null },
    private val logSink: (providerId: String, message: String) -> Unit = { _, _ -> },
    private val httpDiagnosticSink: (providerId: String, detail: ProviderHttpDiagnostic) -> Unit = { _, _ -> },
    private val browserDiagnosticSink: (providerId: String, detail: ProviderBrowserDiagnostic) -> Unit = { _, _ -> },
    private val httpSessions: ProviderHttpSessionStore = ProviderHttpSessionStore(),
    // Injected only by isolated Android contract tests. Production keeps the standard client;
    // ProviderNetworkPolicy still validates every requested origin before interception.
    private val baseHttpClient: OkHttpClient = OkHttpClient(),
    private val p2pServiceFactory: (String) -> ProviderP2pHostService? = { null },
    private val approvedP2pServiceFactory: ((String, ProviderP2pAcquireRequest?) -> ProviderP2pHostService?)? = null,
    val managedFiles: ProviderManagedFileStore = ProviderManagedFileStore(context.applicationContext),
    // Host-owned session material from the live MangaFire site; never exposed to a script.
    private val mangaFireV2MaterialSource: MangaFireV2MaterialSource? = null,
    private val routerDiagnosticSink: (String, String, String) -> Unit = { _, _, _ -> },
) {

    private val context = context.applicationContext

    /** Configuration presence only; never accesses or reports the session material. */
    internal val hasMangaFireV2MaterialSource: Boolean
        get() = mangaFireV2MaterialSource != null

    fun create(
        policy: ProviderHostInvocationPolicy,
        invocationTimeoutMs: Long = ProviderRuntimeLimitsDto().wallClockTimeoutMs,
        mangaBallInventoryScope: MangaBallInventoryScope? = null,
        mangaAllCode17InventoryProjection: Boolean = false,
        inventoryContinuation: MangaAllInventoryContinuationCache.Session? = null,
    ): ProviderHostInvocation {
        val owner = ProviderResourceOwner(
            providerId = policy.providerId,
            invocationId = policy.invocationId,
        )
        val resources = ProviderResourceStore()

        val http = policy.networkOrigins
            .takeIf { it.isNotEmpty() }
            ?.let { origins ->
                DefaultProviderHttpHostService(
                    owner = owner,
                    resources = resources,
                    policy = ProviderNetworkPolicy(
                        allowedOrigins = origins,
                        allowLocalNetwork = policy.allowLocalNetwork,
                    ),
                    cookieJar = httpSessions.cookieJar(policy.providerId),
                    baseClient = baseHttpClient,
                    invocationTimeoutMs = invocationTimeoutMs,
                    mangaBallInventoryScope = mangaBallInventoryScope,
                    mangaAllCode17InventoryProjection = mangaAllCode17InventoryProjection,
                    inventoryContinuation = inventoryContinuation,
                    mangaFireV2Enabled = policy.mangaFireV2Enabled,
                    mangaFireV2MaterialSource = mangaFireV2MaterialSource.takeIf { policy.mangaFireV2Enabled },
                    inventoryReuseSink = { logSink(policy.providerId, "MangaALL inventory continuation reused") },
                    diagnosticSink = { diagnostic ->
                        logSink(policy.providerId, diagnostic.toRuntimeLogMessage())
                        // Structured recorder receives the typed, sanitized counterpart only
                        // during an explicitly started diagnostic capture.
                        runCatching {
                            val linked = if (policy.providerId == "app.tsuzuki.mangaall" &&
                                diagnostic.parentOperationId == null
                            ) {
                                diagnostic.copy(parentOperationId = mangaAllInvocationDiagnosticId(policy.invocationId))
                            } else {
                                diagnostic
                            }
                            httpDiagnosticSink(policy.providerId, linked)
                        }
                    },
                )
            }

        val browser = policy.browserOrigins
            .takeIf { it.isNotEmpty() }
            ?.let { origins ->
                val delegate = AndroidProviderBrowserHostService(
                    context = context,
                    policy = ProviderNetworkPolicy(
                        allowedOrigins = origins,
                        allowLocalNetwork = policy.allowLocalNetwork,
                    ),
                    providerProfileName = providerProfileName(policy.providerId),
                )
                object : ProviderBrowserHostService, AutoCloseable {
                    override suspend fun readText(url: String, cssSelector: String): String {
                        val operationId = UUID.randomUUID().toString()
                        val startedNanos = System.nanoTime()
                        fun emit(
                            phase: ProviderBrowserDiagnosticPhase,
                            failure: ProviderBrowserFailure? = null,
                            httpStatus: Int? = null,
                        ) {
                            runCatching {
                                browserDiagnosticSink(
                                    policy.providerId,
                                    ProviderBrowserDiagnostic(
                                        phase = phase,
                                        elapsedMs = TimeUnit.NANOSECONDS.toMillis(
                                            (System.nanoTime() - startedNanos).coerceAtLeast(0),
                                        ),
                                        failure = failure,
                                        httpStatus = httpStatus,
                                        operationId = operationId,
                                        sourceHost = runCatching { java.net.URI(url).host }.getOrNull(),
                                        parentOperationId = if (policy.providerId == "app.tsuzuki.mangaall") {
                                            mangaAllInvocationDiagnosticId(policy.invocationId)
                                        } else {
                                            null
                                        },
                                    ),
                                )
                            }
                        }
                        emit(ProviderBrowserDiagnosticPhase.STARTED)
                        return try {
                            delegate.readText(url, cssSelector).also {
                                emit(ProviderBrowserDiagnosticPhase.SUCCEEDED)
                            }
                        } catch (error: Throwable) {
                            emit(
                                ProviderBrowserDiagnosticPhase.FAILED,
                                classifyProviderBrowserFailure(error),
                                providerBrowserHttpStatus(error),
                            )
                            throw error
                        }
                    }

                    override fun close() = delegate.close()
                }
            }

        // The private snapshots use reserved shared storage even when the
        // package has NO ordinary tsuzuki.storage permission. Do not broaden
        // generic storage access as a side effect of this separate grant.
        val nativeMangaAllSnapshot = if (policy.mangaAllChapterSnapshotEnabled) {
            MangaAllFutureSnapshotServiceFactory.create(
                owner = owner,
                http = http ?: throw SecurityException("Future MangaALL snapshot requires permitted HTTP origin"),
                resources = resources,
                storage = FileProviderStorageHostService(storageRoot, policy.providerId),
                allowedLanguages = policy.mangaAllChapterSnapshotLanguages,
            )
        } else {
            null
        }

        val services = ProviderHostServices(
            http = http,
            mangaAllChapterSnapshot = nativeMangaAllSnapshot,
            p2p = if (policy.directP2pEnabled) {
                approvedP2pServiceFactory?.invoke(
                    policy.providerId,
                    policy.approvedP2pSelection,
                ) ?: p2pServiceFactory(policy.providerId)
            } else {
                null
            },
            dom = DefaultProviderDomHostService(owner, resources),
            browser = browser,
            storage = if (policy.storageEnabled) {
                FileProviderStorageHostService(
                    root = storageRoot,
                    providerId = policy.providerId,
                )
            } else {
                null
            },
            secrets = policy.allowedSecrets
                .takeIf { it.isNotEmpty() }
                ?.let { keys ->
                    ScopedProviderSecretsHostService(
                        providerId = policy.providerId,
                        allowedKeys = keys,
                        resolver = secretResolver,
                    )
                },
            binary = DefaultProviderBinaryTransformHostService(
                owner = owner,
                resources = resources,
                fetcher = { url ->
                    val service = http
                        ?: throw SecurityException("Provider HTTP permission is required for binary fetch")
                    service.getBinaryBytes(url)
                },
                promoter = { bytes, format ->
                    managedFiles.promote(
                        providerId = policy.providerId,
                        bytes = bytes,
                        format = format,
                    )
                },
            ),
            crypto = DefaultProviderCryptoHostService(owner, resources),
            image = AndroidProviderImageHostService(owner, resources),
            log = BoundedProviderLogHostService { message ->
                if (policy.providerId == "app.tsuzuki.mangaall" && message.startsWith("mangaall_router_v1:")) {
                    runCatching { routerDiagnosticSink(policy.providerId, policy.invocationId, message) }
                } else {
                    logSink(policy.providerId, message)
                }
            },
        )

        val bridge = ProviderHostBridgeAdapter(
            providerId = policy.providerId,
            services = services,
            operationBudget = ProviderHostOperationBudget(policy.maxHostOperations),
        )
        return ProviderHostInvocation(
            owner = owner,
            resources = resources,
            closeables = listOfNotNull<AutoCloseable>(http, browser, bridge),
            bridge = bridge,
        )
    }

    private fun providerProfileName(providerId: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(providerId.encodeToByteArray())
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        return "tsuzuki-provider-${digest.take(24)}"
    }
}

private fun String.boundedSnapshotArg(maxChars: Int, label: String): String {
    if (length > maxChars) throw SecurityException("Future MangaALL $label exceeds IPC limit")
    return this
}

private fun String.boundedSnapshotResult(): String {
    if (length > 48 * 1024 || encodeToByteArray().size > 48 * 1024) {
        throw SecurityException("Future MangaALL chapter page exceeds 48KiB Binder limit")
    }
    return this
}

private fun ProviderHttpDiagnostic.toRuntimeLogMessage(): String =
    buildString {
        append("host_http phase=")
        append(phase.name)
        append(" host=")
        append(host)
        append(" elapsedMs=")
        append(elapsedMs)
        append(" timeoutMs=")
        append(timeoutMs)
        append(" status=")
        append(statusCode ?: "none")
        append(" failure=")
        append(failureFamily?.name ?: "none")
    }

class ProviderHostInvocation internal constructor(
    private val owner: ProviderResourceOwner,
    private val resources: ProviderResourceStore,
    private val closeables: List<AutoCloseable>,
    val bridge: IProviderHostBridge,
) : AutoCloseable {

    override fun close() {
        closeables.forEach { closeable ->
            runCatching { closeable.close() }
        }
        resources.releaseInvocation(owner)
    }
}

private class ProviderHostBridgeAdapter(
    private val providerId: String,
    private val services: ProviderHostServices,
    private val operationBudget: ProviderHostOperationBudget,
) : IProviderHostBridge.Stub(), AutoCloseable {

    private val responseTransfer = ProviderHttpResponseTransfer()

    override fun close() = responseTransfer.close()

    override fun httpRequestStart(requestJson: String?): String = runBlocking {
        val service = requireService(services.http, "http")
        val request = ProviderHttpProtocol.decodeRequest(requestJson.orEmpty())
        responseTransfer.start(service.requestEncoded(request))
    }

    override fun httpResponseRead(token: String?, offset: Int): String =
        responseTransfer.read(token.orEmpty(), offset)

    override fun httpResponseDiscard(token: String?) = responseTransfer.discard(token.orEmpty())

    override fun httpGet(url: String?): String =
        runBlocking { requireService(services.http, "http").getText(url.orEmpty()) }

    override fun httpGetResource(url: String?): String =
        runBlocking { requireService(services.http, "http").getResource(url.orEmpty()).value }

    override fun httpRequest(requestJson: String?): String =
        runBlocking {
            ProviderHttpProtocol.encodeResponse(
                requireService(services.http, "http").request(
                    ProviderHttpProtocol.decodeRequest(requestJson.orEmpty()),
                ),
            )
        }

    override fun p2pAcquire(requestJson: String?): String =
        runBlocking {
            val service = requireService(services.p2p, "p2p")
            val request = ProviderP2pProtocol.decodeRequest(requestJson.orEmpty())
            val response = service.acquire(request)
            when (response) {
                is ProviderP2pAcquireResponse.Ready ->
                    ProviderP2pDiagnostics.record(
                        event = ProviderP2pDiagnosticEvent.HOST_RESPONSE,
                        operationId = request.operationId,
                        providerId = providerId,
                        codes = mapOf(
                            "status" to "READY",
                            "format" to response.format.name,
                        ),
                    )
                is ProviderP2pAcquireResponse.Failure ->
                    ProviderP2pDiagnostics.record(
                        event = ProviderP2pDiagnosticEvent.HOST_RESPONSE,
                        operationId = request.operationId,
                        providerId = providerId,
                        codes = mapOf(
                            "status" to "FAILED",
                            "failure" to response.reason.name,
                        ),
                        priority = LogPriority.WARN,
                    )
                is ProviderP2pAcquireResponse.Pending -> Unit
            }
            ProviderP2pProtocol.encodeResponse(response)
        }

    override fun domSelectText(resourceHandle: String?, cssSelector: String?): String =
        runBlocking {
            requireService(services.dom, "dom").selectText(
                ProviderResourceHandle(resourceHandle.orEmpty()),
                cssSelector.orEmpty(),
            )
        }

    override fun browserReadText(url: String?, cssSelector: String?): String =
        runBlocking {
            requireService(services.browser, "browser").readText(
                url.orEmpty(),
                cssSelector.orEmpty(),
            )
        }

    override fun mangaAllChapterSnapshotStart(workId: String?, language: String?): String =
        runBlocking {
            requireService(services.mangaAllChapterSnapshot, "mangaall-chapter-snapshot").start(
                workId.orEmpty().boundedSnapshotArg(128, "chapter work ID"),
                language.orEmpty().boundedSnapshotArg(16, "chapter language"),
            ).boundedSnapshotResult()
        }

    override fun mangaAllChapterSnapshotNext(workId: String?, language: String?, cursor: String?): String =
        runBlocking {
            requireService(services.mangaAllChapterSnapshot, "mangaall-chapter-snapshot").next(
                workId.orEmpty().boundedSnapshotArg(128, "chapter work ID"),
                language.orEmpty().boundedSnapshotArg(16, "chapter language"),
                cursor.orEmpty().boundedSnapshotArg(128, "chapter cursor"),
            ).boundedSnapshotResult()
        }

    override fun storageGet(key: String?): String? =
        runBlocking { requireService(services.storage, "storage").get(key.orEmpty()) }

    override fun storageSet(key: String?, value: String?) {
        runBlocking {
            requireService(services.storage, "storage").set(
                key.orEmpty(),
                value.orEmpty(),
            )
        }
    }

    override fun storageRemove(key: String?) {
        runBlocking { requireService(services.storage, "storage").remove(key.orEmpty()) }
    }

    override fun secretGet(key: String?): String? =
        runBlocking { requireService(services.secrets, "secrets").get(key.orEmpty()) }

    override fun binaryFetch(url: String?): String =
        runBlocking { requireService(services.binary, "binary").fetch(url.orEmpty()).value }

    override fun binaryZipEntry(resourceHandle: String?, entryName: String?): String =
        runBlocking {
            requireService(services.binary, "binary").zipEntry(
                ProviderResourceHandle(resourceHandle.orEmpty()),
                entryName.orEmpty(),
            ).value
        }

    override fun binaryPromote(resourceHandle: String?, format: String?): String =
        runBlocking {
            requireService(services.binary, "binary").promote(
                resourceHandle = ProviderResourceHandle(resourceHandle.orEmpty()),
                format = ProviderManagedResourceFormat.valueOf(format.orEmpty().uppercase()),
            )
        }

    override fun cryptoAesCbcDecrypt(
        resourceHandle: String?,
        keyHex: String?,
        ivHex: String?,
    ): String =
        runBlocking {
            requireService(services.crypto, "crypto").aesCbcDecrypt(
                ProviderResourceHandle(resourceHandle.orEmpty()),
                keyHex.orEmpty(),
                ivHex.orEmpty(),
            ).value
        }

    override fun imageCrop(
        resourceHandle: String?,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
    ): String =
        runBlocking {
            requireService(services.image, "image").crop(
                ProviderResourceHandle(resourceHandle.orEmpty()),
                x,
                y,
                width,
                height,
            ).value
        }

    override fun imagePixel(resourceHandle: String?, x: Int, y: Int): String =
        runBlocking {
            requireService(services.image, "image").pixel(
                ProviderResourceHandle(resourceHandle.orEmpty()),
                x,
                y,
            )
        }

    override fun logInfo(message: String?) {
        runBlocking { requireService(services.log, "log").info(message.orEmpty()) }
    }

    private fun <T : Any> requireService(
        service: T?,
        name: String,
    ): T {
        operationBudget.consume()
        return service ?: throw SecurityException("Provider Host Service '$name' is not permitted")
    }
}

private class ProviderHostOperationBudget(
    maxOperations: Int,
) {
    private val remaining = AtomicInteger(maxOperations)

    fun consume() {
        val previous = remaining.getAndDecrement()
        if (previous <= 0) {
            remaining.incrementAndGet()
            throw IllegalStateException("Provider Host Service operation budget exhausted")
        }
    }
}
