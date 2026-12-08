package tachiyomi.domain.tsuzuki.catalog.model

data class ClearLogo(
    val wikidataId: String,
    val fileTitle: String,
    val imagePath: String,
    val sourceImageUrl: String,
    val sourcePage: String,
    val licenseName: String,
    val licenseUrl: String?,
    val attribution: String?,
    val trademarkNotice: Boolean,
)
