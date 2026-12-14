package eu.kanade.tachiyomi.ui.tsuzuki.search

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.TabOptions
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.more.settings.screen.SettingsTsuzukiIntegrationsScreen
import eu.kanade.presentation.tsuzuki.catalog.CatalogItemDetailSheet
import eu.kanade.presentation.tsuzuki.search.TsuzukiSearchScreen
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreen
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

data object TsuzukiSearchTab : Tab {

    override val options: TabOptions
        @Composable
        get() = TabOptions(
            index = 1u,
            title = stringResource(MR.strings.tsuzuki_navigation_search),
            icon = painterResource(R.drawable.ic_search_24dp),
        )

    override suspend fun onReselect(navigator: Navigator) = Unit

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val savedMessage = stringResource(MR.strings.manga_added_library)
        val failedMessage = stringResource(MR.strings.tsuzuki_details_library_error)
        val openFailedMessage = stringResource(MR.strings.tsuzuki_catalog_open_title_failed)
        val screenModel = metroViewModel<TsuzukiSearchScreenModel>()
        val state by screenModel.state.collectAsStateWithLifecycle()
        var bibliographicPreview by remember { mutableStateOf<CatalogItem?>(null) }
        var query by rememberSaveable { mutableStateOf("") }

        LaunchedEffect(screenModel) {
            screenModel.events.collect { event ->
                when (event) {
                    is TsuzukiSearchEvent.LibraryFeedback -> {
                        Toast.makeText(
                            context,
                            if (event.success) savedMessage else failedMessage,
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    TsuzukiSearchEvent.OpenTitleFailed -> {
                        Toast.makeText(context, openFailedMessage, Toast.LENGTH_SHORT).show()
                    }
                    is TsuzukiSearchEvent.OpenBibliographicPreview -> {
                        bibliographicPreview = event.item
                    }
                    is TsuzukiSearchEvent.OpenCanonicalTitle -> {
                        navigator.push(
                            CanonicalTitleScreen(event.canonicalTitleId),
                        )
                    }
                }
            }
        }

        LaunchedEffect(screenModel) {
            queryEvent.receiveAsFlow().collectLatest { requestedQuery ->
                query = requestedQuery
                screenModel.search(requestedQuery)
            }
        }

        TsuzukiSearchScreen(
            state = state,
            query = query,
            onQueryChange = { query = it },
            onSearch = screenModel::search,
            onRecentSearch = {
                query = it
                screenModel.search(it)
            },
            onResultClick = screenModel::openResult,
            onSaveResult = { screenModel.saveResult(it) },
            onClearRecent = screenModel::clearRecentSearches,
            onRetry = screenModel::retryCurrentSurface,
            onOpenIntegrations = {
                navigator.push(searchIntegrationsDestination())
            },
        )
        bibliographicPreview?.let { item ->
            CatalogItemDetailSheet(
                item = item,
                readOnly = true,
                onDismissRequest = { bibliographicPreview = null },
            )
        }
    }

    suspend fun search(query: String) {
        if (query.isNotBlank()) {
            queryEvent.send(query)
        }
    }

    private val queryEvent = Channel<String>(capacity = Channel.CONFLATED)
}

internal fun searchIntegrationsDestination(): Screen = SettingsTsuzukiIntegrationsScreen()
