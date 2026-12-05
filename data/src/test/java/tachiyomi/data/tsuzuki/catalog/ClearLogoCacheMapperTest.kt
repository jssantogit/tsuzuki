package tachiyomi.data.tsuzuki.catalog

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.ClearLogo

class ClearLogoCacheMapperTest {

    private val logo = ClearLogo(
        wikidataId = "Q26971382",
        fileTitle = "Naruto logo.svg",
        imagePath = "/data/no_backup/tsuzuki/clear-logos/naruto.png",
        sourceImageUrl = "https://upload.wikimedia.org/example.png",
        sourcePage = "https://commons.wikimedia.org/wiki/File:Naruto_logo.svg",
        licenseName = "Public domain",
        licenseUrl = null,
        attribution = "Example author",
        trademarkNotice = true,
    )

    @Test
    fun `cache key is versioned to invalidate previous resolution policy results`() {
        clearLogoCacheKey("manga:mal:12") shouldBe "clear-logo-v4:manga:mal:12"
    }

    @Test
    fun `stale positive cache entries retain their logo during transient failures`() {
        map("STALE") shouldBe logo
    }

    @Test
    fun `found positive cache entries retain their logo`() {
        map("FOUND") shouldBe logo
    }

    @Test
    fun `negative and error cache entries never expose a logo`() {
        map("NOT_FOUND") shouldBe null
        map("ERROR") shouldBe null
    }

    @Test
    fun `incomplete stale cache entries fail closed`() {
        map("STALE", imagePath = null) shouldBe null
        map("STALE", licenseName = null) shouldBe null
    }

    private fun map(
        status: String,
        imagePath: String? = logo.imagePath,
        licenseName: String? = logo.licenseName,
    ): ClearLogo? = mapCachedClearLogo(
        status = status,
        wikidataId = logo.wikidataId,
        fileTitle = logo.fileTitle,
        imagePath = imagePath,
        sourceImageUrl = logo.sourceImageUrl,
        sourcePage = logo.sourcePage,
        licenseName = licenseName,
        licenseUrl = logo.licenseUrl,
        attribution = logo.attribution,
        trademarkNotice = logo.trademarkNotice,
    )
}
