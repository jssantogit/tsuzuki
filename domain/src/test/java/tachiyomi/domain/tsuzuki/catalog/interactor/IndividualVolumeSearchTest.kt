package tachiyomi.domain.tsuzuki.catalog.interactor

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem

class IndividualVolumeSearchTest {
    private val work = CatalogItem(provider = "mal", providerId = "1", title = "Naruto")
    private val volume8 = CatalogItem(provider = "bangumi", providerId = "8", title = "NARUTO -ナルト- (08)")
    private val volume9 = CatalogItem(provider = "bangumi", providerId = "9", title = "NARUTO -ナルト- (09)")
    private val spinOff = CatalogItem(provider = "mal", providerId = "2", title = "Naruto Gaiden")

    @Test
    fun `unnumbered work search excludes numbered Bangumi siblings without merging identities`() {
        filterIndividualVolumeResults("naruto", listOf(volume8, work, volume9, spinOff)) shouldBe
            listOf(work, spinOff)
    }

    @Test
    fun `explicit volume query and missing work evidence preserve results`() {
        val items = listOf(volume8, work, volume9)
        filterIndividualVolumeResults("Naruto 08", items) shouldBe items
        filterIndividualVolumeResults("Naruto vol. 8", items) shouldBe items
        filterIndividualVolumeResults("Naruto", listOf(volume8, volume9)) shouldBe listOf(volume8, volume9)
        filterIndividualVolumeResults("Naruto", listOf(work, volume8)) shouldBe listOf(work, volume8)
        val onlyVolumes = listOf(volume8, volume9).map { it.copy(titles = mapOf("en" to "Naruto")) }
        filterIndividualVolumeResults("Naruto", onlyVolumes) shouldBe onlyVolumes
    }

    @Test
    fun `other providers and distinct spin off stems stay visible`() {
        val another = volume8.copy(provider = "kitsu")
        val spinOffVolume = volume9.copy(providerId = "99", title = "Naruto Gaiden (01)")
        val items = listOf(work, volume8, volume9, another, spinOffVolume)
        filterIndividualVolumeResults("naruto", items) shouldBe listOf(work, another, spinOffVolume)
    }
}
