package eu.kanade.presentation.tsuzuki.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import kotlinx.coroutines.CancellationException
import mihon.app.di.appGraph
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleIdentity
import tachiyomi.domain.tsuzuki.catalog.model.ClearLogo
import java.io.File

@Composable
internal fun CatalogClearLogoTitle(
    title: String,
    identity: CatalogTitleIdentity?,
    enabled: Boolean,
    imageHeight: Dp,
    textStyle: TextStyle,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val identityKey = identity?.clearLogoLookupKey()
    var logo by remember(identityKey) { mutableStateOf<ClearLogo?>(null) }

    LaunchedEffect(identityKey, enabled) {
        logo = null
        val eligibleIdentity = identity?.takeIf { enabled && it.clearLogoLookupKey() != null }
        if (eligibleIdentity != null) {
            logo = try {
                context.appGraph.resolveClearLogo.execute(eligibleIdentity)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
        }
    }

    var loaded by remember(logo) { mutableStateOf(false) }
    val colors = defaultSkinColors()
    Column(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) { heading() }.testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val resolvedLogo = logo
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            if (resolvedLogo != null) {
                val imageModifier = Modifier.fillMaxWidth(0.92f).height(imageHeight)
                if (loaded) {
                    AsyncImage(
                        model = File(resolvedLogo.imagePath),
                        contentDescription = null,
                        modifier = imageModifier.graphicsLayer {
                            translationY = 1.5.dp.toPx()
                        },
                        contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                        colorFilter = ColorFilter.tint(Color.Black.copy(alpha = 0.55f)),
                    )
                    // A narrow neutral contour around the actual alpha silhouette, not a scaled duplicate.
                    for ((x, y) in listOf(-1f to 0f, 1f to 0f, 0f to -1f, 0f to 1f)) {
                        AsyncImage(
                            model = File(resolvedLogo.imagePath),
                            contentDescription = null,
                            modifier = imageModifier.graphicsLayer {
                                translationX = (x * 0.85f).dp.toPx()
                                translationY = (y * 0.85f).dp.toPx()
                            },
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            colorFilter = ColorFilter.tint(Color.White.copy(alpha = 0.46f)),
                        )
                    }
                }
                AsyncImage(
                    model = File(resolvedLogo.imagePath),
                    contentDescription = title,
                    modifier = imageModifier.alpha(if (loaded) 1f else 0f),
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    onLoading = { loaded = false },
                    onSuccess = { loaded = true },
                    onError = { loaded = false },
                )
            }
            if (shouldShowCatalogTitleTextFallback(resolvedLogo != null, loaded)) {
                Text(
                    text = title,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    style = textStyle,
                    fontWeight = FontWeight.Bold,
                    color = colors.foreground,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

internal fun shouldShowCatalogTitleTextFallback(logoAvailable: Boolean, imageLoaded: Boolean): Boolean =
    !logoAvailable || !imageLoaded
