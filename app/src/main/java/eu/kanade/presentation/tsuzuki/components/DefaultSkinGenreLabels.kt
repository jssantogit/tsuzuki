package eu.kanade.presentation.tsuzuki.components

import androidx.compose.runtime.Composable
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Display and lookup aliases only. Provider values remain unchanged. */
internal val genreTaxonomyResources = mapOf(
    "action" to MR.strings.tsuzuki_list_builder_value_action,
    "adventure" to MR.strings.tsuzuki_list_builder_value_adventure,
    "anime influenced" to MR.strings.tsuzuki_list_builder_value_anime_influenced,
    "cars" to MR.strings.tsuzuki_list_builder_value_cars,
    "comedy" to MR.strings.tsuzuki_list_builder_value_comedy,
    "cooking" to MR.strings.tsuzuki_list_builder_value_cooking,
    "crime" to MR.strings.tsuzuki_list_builder_value_crime,
    "drama" to MR.strings.tsuzuki_list_builder_value_drama,
    "fantasy" to MR.strings.tsuzuki_list_builder_value_fantasy,
    "gore" to MR.strings.tsuzuki_list_builder_value_gore,
    "horror" to MR.strings.tsuzuki_list_builder_value_horror,
    "martial arts" to MR.strings.tsuzuki_catalog_genre_martial_arts,
    "mystery" to MR.strings.tsuzuki_list_builder_value_mystery,
    "psychological" to MR.strings.tsuzuki_list_builder_value_psychological,
    "romance" to MR.strings.tsuzuki_list_builder_value_romance,
    "science fiction" to MR.strings.tsuzuki_list_builder_value_science_fiction,
    "shounen" to MR.strings.tsuzuki_catalog_genre_shounen,
    "shonen" to MR.strings.tsuzuki_catalog_genre_shounen,
    "shōnen" to MR.strings.tsuzuki_catalog_genre_shounen,
    "slice of life" to MR.strings.tsuzuki_list_builder_value_slice_of_life,
    "sports" to MR.strings.tsuzuki_list_builder_value_sports,
    "supernatural" to MR.strings.tsuzuki_list_builder_value_supernatural,
    "adult cast" to MR.strings.tsuzuki_catalog_genre_adult_cast,
    "anthropomorphic" to MR.strings.tsuzuki_catalog_genre_anthropomorphic,
    "award winning" to MR.strings.tsuzuki_catalog_genre_award_winning,
    "childcare" to MR.strings.tsuzuki_catalog_genre_childcare,
    "combat sports" to MR.strings.tsuzuki_catalog_genre_combat_sports,
    "gag humor" to MR.strings.tsuzuki_catalog_genre_gag_humor,
    "historical" to MR.strings.tsuzuki_catalog_genre_historical,
    "military" to MR.strings.tsuzuki_catalog_genre_military,
    "parody" to MR.strings.tsuzuki_catalog_genre_parody,
    "reincarnation" to MR.strings.tsuzuki_catalog_genre_reincarnation,
    "school" to MR.strings.tsuzuki_catalog_genre_school,
    "school life" to MR.strings.tsuzuki_catalog_genre_school,
    "super power" to MR.strings.tsuzuki_catalog_genre_super_power,
    "superpower" to MR.strings.tsuzuki_catalog_genre_super_power,
    "superpowers" to MR.strings.tsuzuki_catalog_genre_super_power,
    "survival" to MR.strings.tsuzuki_catalog_genre_survival,
    "seinen" to MR.strings.tsuzuki_catalog_genre_seinen,
    "josei" to MR.strings.tsuzuki_catalog_genre_josei,
    "shoujo" to MR.strings.tsuzuki_catalog_genre_shoujo,
    "shojo" to MR.strings.tsuzuki_catalog_genre_shoujo,
    "shōjo" to MR.strings.tsuzuki_catalog_genre_shoujo,
    "mecha" to MR.strings.tsuzuki_catalog_genre_mecha,
    "harem" to MR.strings.tsuzuki_catalog_genre_harem,
    "reverse harem" to MR.strings.tsuzuki_catalog_genre_reverse_harem,
    "magical girls" to MR.strings.tsuzuki_catalog_genre_magical_girls,
    "mahou shoujo" to MR.strings.tsuzuki_catalog_genre_magical_girls,
    "music" to MR.strings.tsuzuki_catalog_genre_music,
    "otaku culture" to MR.strings.tsuzuki_catalog_genre_otaku_culture,
)

// Editorial priority applies only to genres actually observed in the catalog.
private val mangaGenrePriority = listOf(
    setOf("school", "school life"),
    setOf("romance"),
    setOf("slice of life"),
    setOf("shounen", "shonen", "shōnen"),
    setOf("seinen"),
    setOf("shoujo", "shojo", "shōjo"),
    setOf("josei"),
    setOf("isekai"),
    setOf("psychological"),
    setOf("mecha"),
    setOf("harem", "reverse harem"),
    setOf("magical girls", "mahou shoujo"),
    setOf("reincarnation"),
    setOf("martial arts"),
    setOf("super power", "superpower", "superpowers"),
    setOf("music", "otaku culture"),
)

internal fun genrePresentationPriority(label: String): Int {
    val key = label.trim().lowercase().replace('_', ' ').replace('-', ' ')
    return mangaGenrePriority.indexOfFirst { key in it }.takeIf { it >= 0 } ?: Int.MAX_VALUE
}

@Composable
internal fun localizedGenreLabel(label: String): String {
    val key = label.trim().lowercase().replace('_', ' ').replace('-', ' ')
    val resource = genreTaxonomyResources[if (key == "sci fi") "science fiction" else key]
    return resource?.let { stringResource(it) } ?: label
}
