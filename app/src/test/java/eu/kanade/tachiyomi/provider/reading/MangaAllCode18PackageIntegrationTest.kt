package eu.kanade.tachiyomi.provider.reading

import eu.kanade.tachiyomi.provider.runtime.ProviderHostInvocationPolicy
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import mihon.app.di.PROVIDER_HOST_API_VERSION
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.provider.packageformat.ProviderPackageActivator
import tachiyomi.core.provider.packageformat.ProviderPackageParser
import tachiyomi.core.provider.runtime.ProviderHostModule
import tachiyomi.core.provider.supplychain.EnrolledProviderRepository
import tachiyomi.core.provider.supplychain.FileProviderRepositoryEnrollmentStore
import tachiyomi.core.provider.supplychain.FileProviderRepositoryTrustStore
import tachiyomi.core.provider.supplychain.ProviderArtifactDescriptor
import tachiyomi.core.provider.supplychain.ProviderArtifactStore
import tachiyomi.core.provider.supplychain.ProviderRepositoryEnrollment
import tachiyomi.core.provider.supplychain.ProviderRepositoryEntryStatus
import tachiyomi.core.provider.supplychain.ProviderRepositoryIndex
import tachiyomi.core.provider.supplychain.ProviderRepositoryManager
import tachiyomi.core.provider.supplychain.ProviderRepositorySigningKey
import tachiyomi.core.provider.supplychain.ProviderRepositoryTransport
import tachiyomi.core.provider.supplychain.SignedProviderRepositoryIndex
import tachiyomi.core.provider.supplychain.sha256Hex
import java.io.File
import java.nio.file.Path
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64

/**
 * Uses the ordinary-built unsigned code18 archive from the pinned companion commit.
 * The P-256 key is ephemeral: this checks actual parser, compatibility,
 * activation, ledger and capability policy, not production-root authorization
 * or isolated Android JS execution. No source network requests.
 */
class MangaAllCode18PackageIntegrationTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `production Host API admits the real code18 package while API1 refuses it`() = runBlocking {
        val archive = System.getenv("MANGAALL_CODE18_PACKAGE")
        assumeTrue(!archive.isNullOrBlank(), "Requires exact code18 package from integration CI")
        val bytes = File(requireNotNull(archive)).readBytes()
        val digest = sha256Hex(bytes)
        digest shouldBe requireNotNull(System.getenv("MANGAALL_CODE18_SHA256"))
        val id = "app.tsuzuki.mangaall"
        val repositoryId = "app.tsuzuki.providers"
        val parsed = ProviderPackageParser().parse(bytes)
        parsed.manifest.id shouldBe id
        parsed.manifest.version.name shouldBe "0.7.5"
        parsed.manifest.version.code shouldBe 18L
        parsed.manifest.minHostApi shouldBe 2
        parsed.manifest.contentLanguages shouldBe setOf("en", "pt-br", "pt", "es")
        parsed.manifest.permissions.mangaAllChapterSnapshot.enabled shouldBe true
        parsed.manifest.permissions.browser?.origins.orEmpty() shouldBe emptySet<String>()
        parsed.manifest.permissions.network?.localNetwork shouldBe false
        parsed.manifest.permissions.storage.enabled shouldBe false
        parsed.manifest.publication shouldBe
            tachiyomi.core.provider.packageformat.ProviderManifestPublication.RELEASE

        val origins = parsed.manifest.permissions.network?.origins.orEmpty()
        ("https://mangaball.net" in origins) shouldBe true
        ("https://mangaball.com" in origins) shouldBe false
        ("https://atsu.moe" in origins) shouldBe true
        ("https://cdn.atsu.moe" in origins) shouldBe true
        ("https://official-website-api.webcomicsapp.com" in origins) shouldBe true
        ("https://*.mangaina.com" in origins) shouldBe true
        ("https://www.webtoons.com" in origins) shouldBe true
        ("https://webtoon-phinf.pstatic.net" in origins) shouldBe true
        ("https://webtoon-image-phinf.pstatic.net" in origins) shouldBe true
        ("https://swebtoon-phinf.pstatic.net" in origins) shouldBe true
        ("https://kagane.moe" in origins) shouldBe false
        ("https://kstatic.to" in origins) shouldBe false
        ("https://onisaga.com" in origins) shouldBe false
        ("https://media.onisaga.com" in origins) shouldBe false

        val key = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }.generateKeyPair()
        val keyId = "fixture-root"
        val index = ProviderRepositoryIndex(
            schemaVersion = 1,
            repositoryId = repositoryId,
            sequence = 43L,
            providers = listOf(
                ProviderArtifactDescriptor(
                    providerId = id,
                    versionName = "0.7.5",
                    versionCode = 18L,
                    artifactUrl = "https://fixture.example/code18.tsz",
                    sha256 = digest,
                    minHostApi = 2,
                ),
            ),
        )
        val payload = Json.encodeToString(index).encodeToByteArray()
        val signed = SignedProviderRepositoryIndex(
            keyId = keyId,
            payload = payload,
            signature = Signature.getInstance("SHA256withECDSA").apply {
                initSign(key.private)
                update(payload)
            }.sign(),
        )
        val enrollment = EnrolledProviderRepository(
            displayName = "Offline fixture",
            enrollment = ProviderRepositoryEnrollment(
                repositoryId = repositoryId,
                indexUrl = "https://fixture.example/index.json",
                signingKey = ProviderRepositorySigningKey(
                    keyId = keyId,
                    publicKeyBase64 = Base64.getEncoder().encodeToString(key.public.encoded),
                ),
            ),
        )
        var fetched = 0
        var validated = 0
        val transport = object : ProviderRepositoryTransport {
            override suspend fun fetchIndex(indexUrl: String): SignedProviderRepositoryIndex = signed

            override suspend fun fetchArtifact(artifactUrl: String): ByteArray {
                fetched++
                return bytes.copyOf()
            }
        }
        fun manager(api: Int, label: String): Pair<ProviderRepositoryManager, ProviderArtifactStore> {
            val root = tempDir.resolve(label)
            val enrollments = FileProviderRepositoryEnrollmentStore(root.resolve("enroll").toFile())
            enrollments.save(enrollment)
            val artifacts = ProviderArtifactStore(root.resolve("artifacts").toFile())
            return ProviderRepositoryManager(
                hostApiVersion = api,
                enrollmentStore = enrollments,
                trustStore = FileProviderRepositoryTrustStore(root.resolve("trust").toFile()),
                artifactStore = artifacts,
                packageActivator = ProviderPackageActivator(
                    hostApiVersion = api,
                    parser = ProviderPackageParser(),
                    artifactStore = artifacts,
                    contractValidator = { artifact, candidate ->
                        validated++
                        sha256Hex(artifact.bytes) == digest &&
                            candidate.manifest == parsed.manifest &&
                            candidate.manifest.capabilities.map { it.id }.toSet() ==
                            setOf("reading.lookup", "reading.chapters", "reading.pages")
                    },
                ),
                transport = transport,
            ) to artifacts
        }

        val (old, oldStore) = manager(1, "old")
        old.refresh(repositoryId).entries.single().status shouldBe ProviderRepositoryEntryStatus.INCOMPATIBLE
        val denied = runCatching { old.install(repositoryId, id) }
        denied.isFailure shouldBe true
        oldStore.current(id) shouldBe null
        validated shouldBe 0

        val (current, store) = manager(PROVIDER_HOST_API_VERSION, "current")
        current.refresh(repositoryId).entries.single().status shouldBe ProviderRepositoryEntryStatus.AVAILABLE
        current.install(repositoryId, id).manifest shouldBe parsed.manifest
        current.snapshot(repositoryId)!!.entries.single().status shouldBe ProviderRepositoryEntryStatus.INSTALLED
        validated shouldBe 1
        (fetched >= 1) shouldBe true
        val installed = StoredProviderScriptPackageSource(store).get(tachiyomi.domain.tsuzuki.provider.ProviderId(id))!!
        installed.installedArtifactSha256 shouldBe digest
        installed.repositoryTrustAnchorSha256 shouldBe sha256Hex(key.public.encoded)
        installed.parsed.manifest shouldBe parsed.manifest
        val policy = ProviderHostInvocationPolicy.fromManifest(parsed.manifest, "code18-package-integration")
        policy.mangaAllChapterSnapshotLanguages shouldBe setOf("en", "pt-br", "pt", "es")
        for (capability in listOf("reading.lookup", "reading.chapters", "reading.pages")) {
            val modules = policy.forCapability(capability).allowedHostModules()
            (ProviderHostModule.HTTP in modules) shouldBe true
            (ProviderHostModule.BROWSER in modules) shouldBe false
            (ProviderHostModule.MANGAALL_CHAPTER_SNAPSHOT in modules) shouldBe (capability == "reading.chapters")
        }
        println("CODE18_REAL_PACKAGE_INSTALL=PASS|HOST_API=$PROVIDER_HOST_API_VERSION|SHA256=$digest|FIXTURE_ROOT")
    }
}
