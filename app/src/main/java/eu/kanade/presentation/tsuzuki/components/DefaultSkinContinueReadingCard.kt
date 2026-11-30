package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.manga.components.MangaCoverLoadEvent
import tachiyomi.domain.tsuzuki.home.model.HomeContinueReadingItem
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/** Shared reading checkpoint presentation; the caller owns navigation and diagnostics. */
@Composable
internal fun DefaultSkinContinueReadingCard(
    item: HomeContinueReadingItem,
    chapterLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLoadEvent: ((MangaCoverLoadEvent) -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    DefaultSkinCard(
        onClick = onClick,
        modifier = modifier.heightIn(min = 112.dp),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MangaCover.Book(
                data = item.coverUrl ?: item.sourceCover,
                fallbackData = listOf(item.sourceCover, item.sourceCover?.url),
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.width(64.dp),
                onLoadEvent = onLoadEvent,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = chapterLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.secondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.lastPageRead > 0) {
                    Text(
                        text = stringResource(MR.strings.tsuzuki_home_page, item.lastPageRead),
                        modifier = Modifier.defaultSkinValuePill(colors.surfaceMuted),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.foreground,
                    )
                }
            }
        }
    }
}
