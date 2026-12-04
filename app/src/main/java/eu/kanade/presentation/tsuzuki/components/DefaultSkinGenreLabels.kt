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
)

@Composable
internal fun localizedGenreLabel(label: String): String {
    val key = label.trim().lowercase().replace('_', ' ').replace('-', ' ')
    val resource = genreTaxonomyResources[if (key == "sci fi") "science fiction" else key]
    return resource?.let { stringResource(it) } ?: label
}
