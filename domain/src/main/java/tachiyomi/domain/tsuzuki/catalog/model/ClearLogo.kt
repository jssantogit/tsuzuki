package tachiyomi.domain.tsuzuki.catalog.model

data class ClearLogo(
    val wikidataId: String,
    val fileTitle: String,
    val imageUrl: String,
    val sourcePage: String,
    val licenseName: String,
    val licenseUrl: String?,
    val attribution: String?,
    val trademarkNotice: Boolean,
)
