package eu.kanade.tachiyomi.provider.reading

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import tachiyomi.core.provider.packageformat.ParsedProviderPackage
import tachiyomi.core.provider.packageformat.ProviderManifestCapability
import tachiyomi.core.provider.packageformat.ProviderManifestNetworkPermission
import tachiyomi.core.provider.packageformat.ProviderManifestPermissions
import tachiyomi.core.provider.packageformat.ProviderManifestVersion
import tachiyomi.core.provider.packageformat.ProviderScriptManifest
import tachiyomi.core.provider.runtime.ProviderRuntimeInvocationResponse
import tachiyomi.core.provider.supplychain.sha256Hex
import tachiyomi.domain.tsuzuki.provider.DefaultProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilities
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
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderErrorCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingChaptersRequest

class MangaFireInventoryEvidenceGatewayTest {
    private val id = ProviderId("app.tsuzuki.mangaall")
    private val repo = "mangaall-isolated-unsigned-research"
    private val name = "MangaALL — isolated unsigned research mangafire"
    private val bytes = "synthetic offline fixture".encodeToByteArray()
    private val manifest = ProviderScriptManifest(
        manifestVersion = 1,
        id = id.value,
        name = name,
        version = ProviderManifestVersion("research", 11),
        minHostApi = 1,
        entrypoint = "main.js",
        capabilities = listOf(ProviderManifestCapability("reading.chapters", 1)),
        permissions = ProviderManifestPermissions(
            network = ProviderManifestNetworkPermission(origins = setOf("https://mangafire.to")),
        ),
        contentLanguages = setOf("en"),
    )
    private val fixture = ActiveProviderScriptPackage(
        repositoryId = repo,
        versionCode = 11,
        bytes = bytes,
        parsed = ParsedProviderPackage(manifest, mapOf("main.js" to bytes)),
    )
    private val request = ProviderReadingChaptersRequest(ProviderBindingRef(id, "en", "mangafire:sample"))
    private val digest = sha256Hex(bytes)
    private val payload = """
        {"items":[
          {"providerChapterId":"mangafire:101","rawLabel":"Ch. 510 - S7-44","rawNumber":510,"language":"en"},
          {"providerChapterId":"mangafire:102","rawLabel":"Ch. 510 - S7-44","rawNumber":510,"language":"en"}
        ],"nextCursor":"2"}
    """.trimIndent()

    private fun gateway(
        pin: String? = digest,
        source: () -> ActiveProviderScriptPackage? = { fixture },
        onInvoke: (String) -> Unit = {},
    ): ScriptProviderReadingGateway {
        val descriptor = ProviderDescriptor(
            id = id,
            name = name,
            version = ProviderVersion("research", 11),
            origin = ProviderOrigin.Repository(repo),
            runtime = ProviderRuntimeKind.SCRIPT,
            capabilities = setOf(ProviderCapabilities.ReadingChaptersV1),
            permissions = ProviderPermissionSet(),
            settings = emptyList(),
            contentLanguages = setOf("en"),
        )
        val registry = DefaultProviderRegistry(
            registrations = {
                listOf(
                    ProviderRegistration(
                        descriptor = descriptor,
                        lifecycleStatus = ProviderLifecycleStatus.ENABLED,
                        configurationFingerprint = "inventory-evidence-test",
                    ),
                )
            },
        )
        return ScriptProviderReadingGateway(
            registry = registry,
            packageSource = ActiveProviderScriptPackageSource { source() },
            invokePackage = ProviderPackageCapabilityInvoker { runtime, _, input, policy ->
                runtime.capabilityId shouldBe "reading.chapters"
                policy.networkOrigins shouldBe setOf("https://mangafire.to")
                onInvoke(input)
                ProviderRuntimeInvocationResponse.success(payload)
            },
            mangaFireInventoryFixtureSha256 = pin,
        )
    }

    @Test
    fun `only explicit diagnostic method emits inventory version and keeps variants`() = runBlocking {
        val inputs = mutableListOf<String>()
        val reader = gateway(onInvoke = { inputs += it })
        reader.chapters(id, request)
        val result = reader.captureMangaFireInventoryEvidence(id, request) as ProviderCallResult.Success
        result.value.items.map { it.providerChapterId } shouldBe listOf("mangafire:101", "mangafire:102")
        result.value.nextCursor?.value shouldBe "2"
        reader.captureMangaFireInventoryEvidence(id, request.copy(cursor = ProviderCursor("2")))
        val decoded = inputs.map { Json.parseToJsonElement(it).jsonObject }
        decoded[0]["inventoryEvidenceVersion"] shouldBe null
        decoded[1]["inventoryEvidenceVersion"]?.jsonPrimitive?.int shouldBe 1
        decoded[2]["cursor"]?.jsonPrimitive?.content shouldBe "2"
        decoded[2]["inventoryEvidenceVersion"]?.jsonPrimitive?.int shouldBe 1
    }

    @Test
    fun `absent pin wrong bytes wrong package and foreign source never invoke`() = runBlocking {
        var calls = 0
        val withoutPin = gateway(pin = null, onInvoke = { calls++ })
        val wrongPin = gateway(pin = "0".repeat(64), onInvoke = { calls++ })
        val wrongName = fixture.copy(parsed = fixture.parsed.copy(manifest = manifest.copy(name = "Other")))
        val wrongFixture = gateway(source = { wrongName }, onInvoke = { calls++ })
        for (reader in listOf(withoutPin, wrongPin, wrongFixture)) {
            val result = reader.captureMangaFireInventoryEvidence(id, request) as ProviderCallResult.Failure
            result.error.code shouldBe ProviderErrorCode.UNAVAILABLE
        }
        val reader = gateway(onInvoke = { calls++ })
        val foreign = request.copy(binding = request.binding.copy(externalWorkId = "mangadot:1"))
        val wrongLanguage = request.copy(binding = request.binding.copy(facetId = "es"))
        for (bad in listOf(foreign, wrongLanguage)) {
            (reader.captureMangaFireInventoryEvidence(id, bad) is ProviderCallResult.Failure) shouldBe true
        }
        calls shouldBe 0
    }

    @Test
    fun `fixture replacement during invocation discards evidence`() = runBlocking {
        var current = fixture
        val reader = gateway(
            source = { current },
            onInvoke = { current = fixture.copy(bytes = "replacement".encodeToByteArray()) },
        )
        val result = reader.captureMangaFireInventoryEvidence(id, request) as ProviderCallResult.Failure
        result.error.code shouldBe ProviderErrorCode.UNAVAILABLE
    }
}
