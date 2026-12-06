package eu.kanade.presentation.tsuzuki.integration

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinValuePill
import eu.kanade.tachiyomi.R
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRating
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.util.Locale

internal data class RatingSummaryEntry(
    val providerId: String,
    val value: Double,
    val maxValue: Double,
)

internal fun buildRatingSummaryEntries(
    tsuzukiRating: TsuzukiRating?,
    providerRatings: List<RatingSummaryEntry>,
): List<RatingSummaryEntry> {
    val candidates = buildList {
        tsuzukiRating?.let { rating ->
            add(RatingSummaryEntry("tsuzuki", rating.value, rating.maxValue))
        }
        addAll(providerRatings)
    }
    val seenProviders = mutableSetOf<String>()
    return candidates.map { it.copy(providerId = it.providerId.trim()) }
        .filter { entry ->
            entry.providerId.isNotEmpty() &&
                entry.value.isFinite() &&
                entry.maxValue.isFinite() &&
                entry.maxValue > 0.0 &&
                entry.value in 0.0..entry.maxValue &&
                seenProviders.add(entry.providerId.lowercase(Locale.ROOT))
        }
}

internal fun CatalogItem.ratingSummaryEntries(): List<RatingSummaryEntry> =
    scores.ifEmpty { listOfNotNull(score) }.map { score ->
        RatingSummaryEntry(
            providerId = score.provider,
            value = score.value,
            maxValue = score.maxValue,
        )
    }

@Composable
internal fun TsuzukiRatingSummary(
    tsuzukiRating: TsuzukiRating?,
    providerRatings: List<RatingSummaryEntry>,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    centered: Boolean = false,
    stateKey: String? = null,
) {
    val entries = remember(tsuzukiRating, providerRatings) {
        buildRatingSummaryEntries(tsuzukiRating, providerRatings)
    }
    if (entries.isEmpty()) return

    val colors = defaultSkinColors()
    val primary = entries.first()
    val additional = entries.drop(1)
    var expanded by rememberSaveable(stateKey) { mutableStateOf(false) }
    val iconSize = if (compact) 16.dp else 20.dp
    val rowHeight = 48.dp
    val horizontalPadding = if (compact) 10.dp else 12.dp
    val textStyle = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodyMedium

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp),
    ) {
        Row(
            modifier = Modifier
                .clip(DefaultSkinShape.Pill)
                .background(colors.surfaceMuted)
                .then(
                    if (additional.isNotEmpty()) {
                        Modifier.clickable(role = Role.Button) { expanded = !expanded }
                    } else {
                        Modifier
                    },
                )
                .heightIn(min = rowHeight)
                .padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
        ) {
            RatingProviderIcon(primary.providerId, iconSize)
            Text(
                text = ratingScaleLabel(primary.providerId, primary.value, primary.maxValue),
                color = colors.foreground,
                style = textStyle,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (additional.isNotEmpty()) {
                Text(
                    text = "+${additional.size}",
                    modifier = Modifier.defaultSkinValuePill(colors.surface),
                    color = colors.foreground,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (expanded && additional.isNotEmpty()) {
            DefaultSkinCard(
                modifier = Modifier.fillMaxWidth().testTag("tsuzuki_rating_details"),
            ) {
                Column(modifier = Modifier.padding(horizontal = if (compact) 8.dp else 12.dp)) {
                    additional.forEachIndexed { index, entry ->
                        if (index > 0) HorizontalDivider(color = colors.outline.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 8.dp),
                        ) {
                            RatingProviderIcon(entry.providerId, iconSize)
                            Text(
                                text = integrationDisplayName(entry.providerId),
                                modifier = Modifier.weight(1f),
                                color = colors.secondary,
                                style = if (compact) {
                                    MaterialTheme.typography.labelSmall
                                } else {
                                    MaterialTheme.typography.bodyMedium
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = ratingScaleLabel(entry.providerId, entry.value, entry.maxValue),
                                color = colors.foreground,
                                style = textStyle,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RatingProviderIcon(providerId: String, size: Dp) {
    if (providerId.equals("tsuzuki", ignoreCase = true)) {
        Image(
            painter = painterResource(R.drawable.tsuzuki_rating),
            contentDescription = stringResource(MR.strings.tsuzuki_details_tsuzuki_rating),
            modifier = Modifier.size(size),
        )
    } else {
        IntegrationBrandIcon(providerId = providerId, size = size)
    }
}
