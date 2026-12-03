package tachiyomi.domain.tsuzuki.home.model

import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat

data class HeroTitleLogo(
    val imageUrl: String,
    val sourcePage: String,
    val identitySource: String,
)

/**
 * Curated pilot only. The Wikimedia file page describes the original manga logo
 * as PD-textlogo, with a separate trademark notice. No images are bundled.
 * No title lookup, provider query, or new canonical identity is produced here.
 */
private val narutoLogo = HeroTitleLogo(
    imageUrl = "https://thumb.wikimedia.org/wikipedia/commons/thumb/c/c9/Naruto_logo.svg/960px-Naruto_logo.svg.png",
    sourcePage = "https://commons.wikimedia.org/wiki/File:Naruto_logo.svg",
    identitySource = "https://www.wikidata.org/wiki/Q114963866",
)

fun resolveHeroTitleLogo(item: CatalogItem): HeroTitleLogo? {
    if (item.format != CatalogItemFormat.MANGA) return null

    val known = mapOf("mal" to "11", "anilist" to "30011")
    val evidence = buildList {
        if (item.provider in known) add(item.provider to item.providerId)
        item.externalIds.forEach { (provider, id) ->
            if (provider in known) add(provider to id)
        }
    }
    if (evidence.isEmpty() || evidence.any { (provider, id) -> known[provider] != id }) return null
    return narutoLogo
}
