package eu.kanade.presentation.more.settings.screen

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import eu.kanade.tachiyomi.ui.webview.OfficialReaderSite
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration

/**
 * Explicit browser-only validation entry for the code13 development build.
 * It never creates work bindings, chapters, downloads or native Reader options.
 */
internal fun showKaganeWebProbe(registration: ProviderRegistration): Boolean =
    registration.descriptor.id.value == "app.tsuzuki.mangaall" &&
        registration.descriptor.version.code == 13L &&
        registration.lifecycleStatus == ProviderLifecycleStatus.ENABLED

@Composable
internal fun KaganeWebProbeAction() {
    val context = LocalContext.current
    TextButton(
        onClick = {
            context.startActivity(WebViewActivity.newOfficialReaderIntent(context, OfficialReaderSite.KAGANE))
        },
    ) {
        Text("Kagane · WebView")
    }
}
