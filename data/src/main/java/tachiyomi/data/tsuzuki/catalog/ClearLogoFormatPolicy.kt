package tachiyomi.data.tsuzuki.catalog

import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat

internal object ClearLogoFormatPolicy {

    fun allowedWikidataTypes(format: CatalogItemFormat): Set<String> = when (format) {
        CatalogItemFormat.MANGA -> setOf(
            "Q8274",
            "Q21198342",
            "Q21202185",
            "Q114830535",
            "Q470137",
        )
        CatalogItemFormat.ONE_SHOT -> setOf("Q21202185", "Q8274")
        CatalogItemFormat.MANHWA -> setOf("Q74262765", "Q562214")
        CatalogItemFormat.MANHUA -> setOf("Q754669", "Q137637896", "Q133863495", "Q137644978")
        CatalogItemFormat.DOUJIN -> setOf("Q8274", "Q21198342", "Q21202185")
        CatalogItemFormat.WEBTOON -> setOf("Q7978994")
        else -> emptySet()
    }
}
