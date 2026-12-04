package eu.kanade.presentation.tsuzuki.integration

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.R
import java.math.BigDecimal
import java.math.RoundingMode

@Composable
fun IntegrationBrandIcon(
    providerId: String,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
) {
    val drawable = integrationBrandDrawable(providerId) ?: return
    if (providerId.equals("tsuzuki", ignoreCase = true)) {
        Icon(
            painter = painterResource(drawable),
            contentDescription = integrationDisplayName(providerId),
            tint = MaterialTheme.colorScheme.onSurface,
            modifier = modifier.size(size),
        )
    } else {
        Image(
            painter = painterResource(drawable),
            contentDescription = integrationDisplayName(providerId),
            modifier = modifier
                .size(size)
                .clip(MaterialTheme.shapes.small),
        )
    }
}

@Composable
fun IntegrationAttribution(
    providerId: String,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IntegrationBrandIcon(providerId = providerId, size = size)
        Text(
            text = integrationDisplayName(providerId),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@DrawableRes
internal fun integrationBrandDrawable(providerId: String): Int? = when (providerId.lowercase()) {
    "tsuzuki" -> R.drawable.ic_mihon
    "anilist" -> R.drawable.brand_anilist
    "mal" -> R.drawable.brand_myanimelist
    "kitsu" -> R.drawable.brand_kitsu
    "mangaupdates" -> R.drawable.brand_mangaupdates
    "mangadex" -> R.drawable.brand_mangadex
    "bangumi" -> R.drawable.brand_bangumi
    "shikimori" -> R.drawable.brand_shikimori
    "hikka" -> R.drawable.brand_hikka
    else -> null
}

internal fun integrationDisplayName(providerId: String): String = when (providerId.lowercase()) {
    "tsuzuki" -> "Tsuzuki"
    "anilist" -> "AniList"
    "mal" -> "MyAnimeList"
    "kitsu" -> "Kitsu"
    "mangaupdates" -> "MangaUpdates"
    "mangadex" -> "MangaDex"
    "bangumi" -> "Bangumi"
    "shikimori" -> "Shikimori"
    "hikka" -> "Hikka"
    else -> providerId
}

internal fun ratingScaleLabel(
    providerId: String,
    value: Double,
    maxValue: Double,
): String {
    val displayedValue = value.toCompactRatingNumber()
    if (providerId.lowercase() in PERCENT_RATING_PROVIDERS && maxValue == 100.0) {
        return "$displayedValue%"
    }
    if (maxValue <= 0.0) {
        return displayedValue
    }
    return "$displayedValue/${maxValue.toCompactRatingNumber()}"
}

private fun Double.toCompactRatingNumber(): String =
    if (isFinite()) {
        BigDecimal.valueOf(this).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
    } else {
        toString()
    }

private val PERCENT_RATING_PROVIDERS = setOf("kitsu")
