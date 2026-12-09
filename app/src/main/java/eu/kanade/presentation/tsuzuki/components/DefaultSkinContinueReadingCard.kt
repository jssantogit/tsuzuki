package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.manga.components.MangaCoverFrame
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
    editorial: Boolean = false,
    compact: Boolean = false,
) {
    val colors = defaultSkinColors()
    val banner = item.bannerUrl?.takeIf { it.isNotBlank() }
    var bannerFailed by remember(banner) { mutableStateOf(false) }
    if (editorial && banner != null && !bannerFailed) {
        DefaultSkinCard(onClick = onClick, modifier = modifier, shape = DefaultSkinShape.WorkCard) {
            Box(Modifier.fillMaxWidth().height(148.dp)) {
                MangaCoverFrame(
                    data = banner,
                    ambientArtworkKey = item.canonicalTitleId,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    shape = DefaultSkinShape.WorkCard,
                    modifier = Modifier.matchParentSize(),
                    onLoadEvent = { event ->
                        onLoadEvent?.invoke(event)
                        if (event is MangaCoverLoadEvent.Failed && !event.willFallback) bannerFailed = true
                    },
                )
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.92f))),
                    ),
                )
                Column(
                    modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = chapterLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.lastPageRead > 0) {
                        Text(
                            text = stringResource(MR.strings.tsuzuki_home_page, item.lastPageRead),
                            style = MaterialTheme.typography.labelMedium,
                            color = Color.White,
                        )
                    }
                }
            }
        }
        return
    }
    DefaultSkinCard(
        onClick = onClick,
        modifier = modifier.heightIn(min = if (compact) 100.dp else 112.dp),
        shape = DefaultSkinShape.WorkCard,
    ) {
        Row(
            modifier = Modifier.padding(if (compact) 10.dp else 8.dp),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MangaCover.Book(
                data = item.coverUrl ?: item.sourceCover,
                fallbackData = listOf(item.sourceCover, item.sourceCover?.url),
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                shape = DefaultSkinShape.WorkCard,
                modifier = Modifier.width(if (compact) 52.dp else 64.dp),
                onLoadEvent = onLoadEvent,
                ambientArtworkKey = item.canonicalTitleId,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 6.dp),
            ) {
                Text(
                    text = item.title,
                    style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = chapterLabel,
                    style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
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
