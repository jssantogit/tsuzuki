package eu.kanade.presentation.tsuzuki.catalog

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCardSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.integration.IntegrationAttribution
import eu.kanade.presentation.tsuzuki.integration.TsuzukiRatingSummary
import eu.kanade.presentation.tsuzuki.integration.ratingScaleLabel
import eu.kanade.presentation.tsuzuki.integration.ratingSummaryEntries
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.preferredDisplayTitle

@Composable
fun CatalogItemCard(
    item: CatalogItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val skin = defaultSkinColors()
    val legacyColors = CardDefaults.cardColors(
        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
    )
    DefaultSkinCardSurface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = DefaultSkinShape.WorkCard,
        legacyContainerColor = legacyColors.containerColor,
        legacyContentColor = legacyColors.contentColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MangaCover.Book(
                data = item.coverUrl,
                contentDescription = item.preferredDisplayTitle(),
                modifier = Modifier.width(64.dp),
                shape = DefaultSkinShape.WorkCard,
            )

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp),
            ) {
                Text(
                    text = item.preferredDisplayTitle(),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                if (item.format != CatalogItemFormat.UNKNOWN) {
                    Text(
                        text = item.format.name.lowercase().replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (skin.isProgressive) skin.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }

                IntegrationAttribution(
                    providerId = item.provider,
                    modifier = Modifier.padding(top = 2.dp),
                )

                TsuzukiRatingSummary(
                    tsuzukiRating = item.tsuzukiRating,
                    providerRatings = item.ratingSummaryEntries(),
                    modifier = Modifier.padding(top = 2.dp),
                    compact = true,
                    stateKey = "catalog:${item.provider}:${item.providerId}",
                )

                item.synopsis?.let { synopsis ->
                    Text(
                        text = synopsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (skin.isProgressive) skin.secondary else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
fun CatalogCompactCard(
    item: CatalogItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(120.dp)
            .clickable(onClick = onClick),
    ) {
        MangaCover.Book(
            data = item.coverUrl,
            contentDescription = item.preferredDisplayTitle(),
            modifier = Modifier.fillMaxWidth(),
            shape = DefaultSkinShape.WorkCard,
        )
        Text(
            text = item.preferredDisplayTitle(),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp),
        )
        IntegrationAttribution(
            providerId = item.provider,
            modifier = Modifier.padding(top = 2.dp),
            size = 12.dp,
        )
        TsuzukiRatingSummary(
            tsuzukiRating = item.tsuzukiRating,
            providerRatings = item.ratingSummaryEntries(),
            modifier = Modifier.padding(top = 2.dp),
            compact = true,
            stateKey = "catalog-compact:${item.provider}:${item.providerId}",
        )
    }
}

internal fun catalogRatingLabel(score: CatalogScore): String =
    ratingScaleLabel(
        providerId = score.provider,
        value = score.value,
        maxValue = score.maxValue,
    )
