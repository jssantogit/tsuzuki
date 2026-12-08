package eu.kanade.presentation.tsuzuki.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.ambient.AmbientArtworkScope
import eu.kanade.presentation.theme.ambient.LocalProgressiveNavigationInset
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinColors
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContextHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContinueReadingCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPageTitle
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSectionLabel
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSpacing
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinCanvas
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinGroupedTone
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.Settings
import tachiyomi.domain.tsuzuki.account.model.AccountState
import tachiyomi.domain.tsuzuki.home.model.HomeContinueReadingItem
import tachiyomi.domain.tsuzuki.profile.model.ProfileSnapshot
import tachiyomi.domain.tsuzuki.profile.model.ProfileTrackerState
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun TsuzukiProfileScreen(
    snapshot: ProfileSnapshot?,
    continueReading: List<HomeContinueReadingItem>,
    onSettings: () -> Unit,
    onAccount: () -> Unit,
    onTracking: () -> Unit,
    onContinueReading: (HomeContinueReadingItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val readingItems = remember(continueReading) { continueReading.take(MAX_PROFILE_READING_ITEMS) }
    AmbientArtworkScope(listOf("profile", readingItems.map { it.canonicalTitleId })) {
        val colors = defaultSkinColors()
        val pagerState = rememberPagerState(pageCount = { readingItems.size })
        val scrollState = rememberScrollState()

        Box(
            modifier = modifier
                .fillMaxSize()
                .defaultSkinCanvas(colors),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = PROFILE_CONTENT_MAX_WIDTH)
                    .fillMaxWidth()
                    .verticalScroll(scrollState)
                    .padding(bottom = 32.dp + LocalProgressiveNavigationInset.current),
            ) {
                DefaultSkinContextHeader(
                    modifier = Modifier
                        .statusBarsPadding()
                        .padding(horizontal = DefaultSkinSpacing.PageHorizontal, vertical = 4.dp),
                ) {
                    DefaultSkinPageTitle(
                        text = stringResource(MR.strings.tsuzuki_profile_skin_title),
                        modifier = Modifier.weight(1f),
                    )
                    DefaultSkinToolbarAction(onClick = onSettings) {
                        Icon(
                            imageVector = MaterialSymbols.Rounded.Settings,
                            contentDescription = stringResource(MR.strings.tsuzuki_profile_settings),
                            tint = colors.foreground,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }

                IdentityHeader(
                    account = snapshot?.account,
                    displayName = snapshot?.displayName,
                    colors = colors,
                    onAccount = onAccount,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp).padding(horizontal = DefaultSkinSpacing.PageHorizontal),
                )

                if (snapshot == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 32.dp, bottom = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                color = colors.foreground,
                                strokeWidth = 2.dp,
                            )
                            Text(
                                text = stringResource(MR.strings.tsuzuki_profile_loading),
                                color = colors.secondary,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(start = 10.dp),
                            )
                        }
                    }
                } else {
                    ProfileStatistics(
                        snapshot = snapshot,
                        colors = colors,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                top = DefaultSkinSpacing.Section,
                            ).padding(horizontal = DefaultSkinSpacing.PageHorizontal),
                    )
                }

                if (readingItems.isNotEmpty()) {
                    ProfileSectionTitle(
                        title = stringResource(MR.strings.tsuzuki_profile_continue_reading),
                        modifier = Modifier.padding(top = DefaultSkinSpacing.Section, bottom = 12.dp)
                            .padding(horizontal = DefaultSkinSpacing.PageHorizontal),
                    )
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = DefaultSkinSpacing.PageHorizontal),
                        pageSpacing = 12.dp,
                        key = { page -> readingItems[page].canonicalTitleId },
                    ) { page ->
                        val item = readingItems[page]
                        ContinueReadingCard(
                            item = item,
                            accessibilityPosition = stringResource(
                                MR.strings.tsuzuki_profile_pager_position,
                                page + 1,
                                readingItems.size,
                            ),
                            onClick = { onContinueReading(item) },
                        )
                    }
                    if (readingItems.size > 1) {
                        PagerIndicator(
                            count = readingItems.size,
                            selected = pagerState.currentPage,
                            colors = colors,
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .padding(top = 14.dp),
                        )
                    }
                }

                if (snapshot != null && snapshot.trackers.isNotEmpty()) {
                    TrackingSummary(
                        trackers = snapshot.trackers,
                        colors = colors,
                        onClick = onTracking,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 24.dp)
                            .padding(horizontal = DefaultSkinSpacing.PageHorizontal),
                    )
                }
            }
        }
    }
}

@Composable
private fun IdentityHeader(
    account: AccountState?,
    displayName: String?,
    colors: DefaultSkinColors,
    onAccount: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(colors.surface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Person,
                contentDescription = stringResource(MR.strings.tsuzuki_profile_avatar_description),
                tint = colors.secondary,
                modifier = Modifier.size(28.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val title = when (account) {
                null -> null
                AccountState.LoggedOut -> stringResource(MR.strings.tsuzuki_profile_guest)
                is AccountState.Authenticated -> displayName?.takeIf(String::isNotBlank)
                    ?: stringResource(MR.strings.tsuzuki_profile_skin_account)
                is AccountState.EmailConfirmationRequired ->
                    stringResource(MR.strings.tsuzuki_profile_confirmation_title)
            }
            if (title != null) {
                Text(
                    text = title,
                    color = colors.foreground,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when (account) {
                null -> Unit
                AccountState.LoggedOut -> DefaultSkinPrimaryButton(
                    text = stringResource(MR.strings.tsuzuki_profile_guest_action),
                    onClick = onAccount,
                )
                is AccountState.Authenticated -> DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_profile_skin_manage_account),
                    onClick = onAccount,
                )
                is AccountState.EmailConfirmationRequired -> DefaultSkinPrimaryButton(
                    text = stringResource(MR.strings.tsuzuki_profile_confirmation_action),
                    onClick = onAccount,
                )
            }
        }
    }
}

@Composable
private fun ProfileStatistics(
    snapshot: ProfileSnapshot,
    colors: DefaultSkinColors,
    modifier: Modifier = Modifier,
) {
    val completedLabel = stringResource(MR.strings.tsuzuki_profile_completed_titles)
    val chaptersLabel = stringResource(MR.strings.tsuzuki_profile_chapters_read)
    val pagesLabel = stringResource(MR.strings.tsuzuki_profile_pages_read)
    val metrics = buildList {
        add(completedLabel to snapshot.reading.completedTitles.toString())
        add(stringResource(MR.strings.tsuzuki_profile_skin_reading) to snapshot.reading.currentlyReading.toString())
        add(chaptersLabel to snapshot.reading.chaptersRead.toString())
        snapshot.reading.pagesRead?.let { pages -> add(pagesLabel to pages.toString()) }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        ProfileSectionTitle(stringResource(MR.strings.tsuzuki_profile_skin_activity))
        DefaultSkinCard {
            BoxWithConstraints(
                modifier = Modifier.fillMaxWidth().defaultSkinGroupedTone(colors).padding(12.dp),
            ) {
                val fontScale = LocalDensity.current.fontScale
                val columnCount = when {
                    maxWidth < 220.dp || fontScale > 1.6f -> 1
                    metrics.size == 3 && maxWidth >= 264.dp && fontScale <= 1.3f -> 3
                    else -> 2
                }
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    metrics.chunked(columnCount).forEach { group ->
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            group.forEach { (label, value) ->
                                Column(
                                    modifier = Modifier.weight(1f).padding(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = value,
                                        color = colors.foreground,
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = label,
                                        color = colors.secondary,
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileSectionTitle(title: String, modifier: Modifier = Modifier) {
    DefaultSkinSectionLabel(text = title, modifier = modifier)
}

@Composable
private fun ContinueReadingCard(
    item: HomeContinueReadingItem,
    accessibilityPosition: String,
    onClick: () -> Unit,
) {
    DefaultSkinContinueReadingCard(
        item = item,
        chapterLabel = stringResource(MR.strings.tsuzuki_profile_reading_checkpoint, item.chapterDisplayNumber),
        modifier = Modifier.fillMaxWidth().semantics { stateDescription = accessibilityPosition },
        onClick = onClick,
    )
}

@Composable
private fun PagerIndicator(
    count: Int,
    selected: Int,
    colors: DefaultSkinColors,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { index ->
            Box(
                modifier = Modifier
                    .size(if (index == selected) 7.dp else 6.dp)
                    .clip(CircleShape)
                    .background(if (index == selected) colors.foreground else colors.outline),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackingSummary(
    trackers: List<ProfileTrackerState>,
    colors: DefaultSkinColors,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val connectedTrackers = trackers.filter { it.isLoggedIn }
    val context = LocalContext.current
    val trackerManager = remember(context) { context.appGraph.trackerManager }
    val connected = pluralStringResource(
        MR.plurals.tsuzuki_profile_connected_count,
        connectedTrackers.size,
        connectedTrackers.size,
    )
    val registered = pluralStringResource(
        MR.plurals.tsuzuki_profile_registered_count,
        trackers.size,
        trackers.size,
    )
    val statusSummary = "$connected · $registered"
    Column(modifier = modifier) {
        ProfileSectionTitle(
            title = stringResource(MR.strings.tsuzuki_profile_tracking),
            modifier = Modifier.padding(bottom = 12.dp),
        )
        DefaultSkinCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultSkinGroupedTone(colors)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (connectedTrackers.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        connectedTrackers.forEach { tracker ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                val service = trackerManager.get(tracker.id)
                                if (service != null) {
                                    Image(
                                        painter = painterResource(service.getLogo()),
                                        contentDescription = null,
                                        modifier = Modifier.size(32.dp).clip(MaterialTheme.shapes.small),
                                    )
                                }
                                Text(
                                    text = tracker.name,
                                    color = colors.foreground,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
                Text(
                    text = statusSummary,
                    color = colors.secondary,
                    style = MaterialTheme.typography.bodySmall,
                )
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_profile_open_tracking),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onClick,
                )
            }
        }
    }
}

private const val MAX_PROFILE_READING_ITEMS = 5
private val PROFILE_CONTENT_MAX_WIDTH = 720.dp
