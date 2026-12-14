package eu.kanade.tachiyomi.ui.tsuzuki.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.tsuzuki.catalog.CatalogItemDetailSheet
import eu.kanade.presentation.tsuzuki.home.TsuzukiHomeScreen
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionBrowseScreen
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionsScreen
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreen
import eu.kanade.tachiyomi.ui.tsuzuki.search.TsuzukiSearchTab
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

data object TsuzukiHomeTab : Tab {

    override val options: TabOptions
        @Composable
        get() = TabOptions(
            index = 0u,
            title = stringResource(MR.strings.tsuzuki_navigation_home),
            icon = painterResource(R.drawable.ic_tsuzuki_home_24dp),
        )

    override suspend fun onReselect(navigator: Navigator) = Unit

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val tabNavigator = LocalTabNavigator.current
        val screenModel = metroViewModel<TsuzukiHomeScreenModel>()
        val state by screenModel.state.collectAsStateWithLifecycle()
        var bibliographicPreview by remember { mutableStateOf<CatalogItem?>(null) }

        TsuzukiHomeScreen(
            state = state,
            onHeroDetails = screenModel::openCatalogItem,
            onDiscover = { tabNavigator.current = TsuzukiSearchTab },
            onCreateCollection = { navigator.push(CollectionsScreen(initialCreateCollection = true)) },
            onContinueReading = { item ->
                context.startActivity(
                    ReaderActivity.newCanonicalIntent(
                        context = context,
                        canonicalChapterId = item.canonicalChapterId,
                    ),
                )
            },
            onFolder = { collectionId, folderId ->
                navigator.push(
                    homeFolderDestination(
                        collectionId = collectionId,
                        folderId = folderId,
                    ),
                )
            },
        )

        LaunchedEffect(screenModel) {
            screenModel.events.collect { event ->
                when (event) {
                    is TsuzukiHomeEvent.OpenBibliographicPreview -> {
                        bibliographicPreview = event.item
                    }
                    is TsuzukiHomeEvent.OpenCanonicalTitle -> {
                        navigator.push(CanonicalTitleScreen(event.canonicalTitleId))
                    }
                }
            }
        }

        LaunchedEffect(Unit) {
            (context as? MainActivity)?.ready = true
        }
        bibliographicPreview?.let { item ->
            CatalogItemDetailSheet(
                item = item,
                readOnly = true,
                onDismissRequest = { bibliographicPreview = null },
            )
        }
    }
}

internal fun homeFolderDestination(
    collectionId: String,
    folderId: String,
) = CollectionBrowseScreen(collectionId = collectionId, initialFolderId = folderId)
