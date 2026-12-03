package eu.kanade.presentation.tsuzuki.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import kotlinx.coroutines.CancellationException
import mihon.app.di.appGraph
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleIdentity
import tachiyomi.domain.tsuzuki.catalog.model.ClearLogo
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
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
        modifier = modifier.fillMaxWidth().semantics { heading() }.testTag(testTag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val resolvedLogo = logo
        Box(
            modifier = Modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            if (resolvedLogo != null) {
                AsyncImage(
                    model = File(resolvedLogo.imagePath),
                    contentDescription = title,
                    modifier = Modifier.fillMaxWidth(0.85f).height(imageHeight)
                        .alpha(if (loaded) 1f else 0f),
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

        if (loaded && resolvedLogo != null) {
            val licenseLabel = if (resolvedLogo.licenseName.equals("Public domain", ignoreCase = true)) {
                stringResource(MR.strings.tsuzuki_clearlogo_public_domain)
            } else {
                resolvedLogo.licenseName
            }
            val trademarkLabel = stringResource(MR.strings.tsuzuki_clearlogo_trademark_notice)
            val commonsLabel = stringResource(MR.strings.tsuzuki_clearlogo_wikimedia_commons)
            val linkStyles = TextLinkStyles(
                style = SpanStyle(
                    color = colors.secondary,
                    textDecoration = TextDecoration.Underline,
                ),
            )
            val credit = buildAnnotatedString {
                resolvedLogo.attribution?.takeIf(String::isNotBlank)?.let {
                    append(it)
                    append(" · ")
                }
                val licenseUrl = resolvedLogo.licenseUrl
                if (licenseUrl != null) {
                    withLink(LinkAnnotation.Url(url = licenseUrl, styles = linkStyles)) {
                        append(licenseLabel)
                    }
                } else {
                    append(licenseLabel)
                }
                if (resolvedLogo.trademarkNotice) {
                    append(" · ")
                    append(trademarkLabel)
                }
                append(" · ")
                withLink(LinkAnnotation.Url(url = resolvedLogo.sourcePage, styles = linkStyles)) {
                    append(commonsLabel)
                }
            }
            Text(
                text = credit,
                modifier = Modifier.testTag("$testTag:credits"),
                color = colors.secondary,
                style = MaterialTheme.typography.labelSmall,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}


internal fun shouldShowCatalogTitleTextFallback(logoAvailable: Boolean, imageLoaded: Boolean): Boolean =
    !logoAvailable || !imageLoaded
