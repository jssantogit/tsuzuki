package eu.kanade.presentation.tsuzuki.profile

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinColors
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContextHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPageTitle
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSectionLabel
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinValuePill
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Person
import mihon.icons.materialsymbols.rounded.Settings
import tachiyomi.domain.tsuzuki.account.model.AccountState
import tachiyomi.domain.tsuzuki.home.model.HomeContinueReadingItem
import tachiyomi.domain.tsuzuki.profile.model.ProfileSnapshot
import tachiyomi.domain.tsuzuki.profile.model.ProfileTrackerState
import tachiyomi.i18n.MR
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
    val colors = defaultSkinColors()
    val readingItems = remember(continueReading) { continueReading.take(MAX_PROFILE_READING_ITEMS) }
    val pagerState = rememberPagerState(pageCount = { readingItems.size })
    val scrollState = rememberScrollState()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.canvas),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = PROFILE_CONTENT_MAX_WIDTH)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(bottom = 32.dp),
        ) {
            DefaultSkinContextHeader(
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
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
                    .padding(top = 16.dp, start = 24.dp, end = 24.dp),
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
                        .padding(top = 24.dp, start = 24.dp, end = 24.dp),
                )
            }

            if (readingItems.isNotEmpty()) {
                ProfileSectionTitle(
                    title = stringResource(MR.strings.tsuzuki_profile_continue_reading),
                    modifier = Modifier.padding(top = 24.dp, start = 24.dp, end = 24.dp, bottom = 12.dp),
                )
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    pageSpacing = 12.dp,
                    key = { page -> readingItems[page].canonicalTitleId },
                ) { page ->
                    val item = readingItems[page]
                    ContinueReadingCard(
                        item = item,
                        colors = colors,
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
                        .padding(horizontal = 24.dp),
                )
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
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(colors.surface),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Person,
                contentDescription = stringResource(MR.strings.tsuzuki_profile_avatar_description),
                tint = colors.secondary,
                modifier = Modifier.size(42.dp),
            )
        }

        when (account) {
            null -> Unit
            AccountState.LoggedOut -> {
                Text(
                    text = stringResource(MR.strings.tsuzuki_profile_guest),
                    color = colors.foreground,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 18.dp),
                )
                DefaultSkinPrimaryButton(
                    text = stringResource(MR.strings.tsuzuki_profile_guest_action),
                    onClick = onAccount,
                    modifier = Modifier
                        .padding(top = 16.dp)
                        .widthIn(min = 184.dp),
                )
            }
            is AccountState.Authenticated -> {
                Text(
                    text = displayName?.takeIf(String::isNotBlank)
                        ?: stringResource(MR.strings.tsuzuki_profile_skin_account),
                    color = colors.foreground,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 12.dp),
                )
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_profile_skin_manage_account),
                    onClick = onAccount,
                    modifier = Modifier.padding(top = 12.dp),
                )
            }
            is AccountState.EmailConfirmationRequired -> {
                Text(
                    text = stringResource(MR.strings.tsuzuki_profile_confirmation_title),
                    color = colors.foreground,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 18.dp),
                )
                DefaultSkinPrimaryButton(
                    text = stringResource(MR.strings.tsuzuki_profile_confirmation_action),
                    onClick = onAccount,
                    modifier = Modifier
                        .padding(top = 16.dp)
                        .widthIn(min = 184.dp),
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
            Column(
                modifier = Modifier.fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                metrics.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        pair.forEach { (label, value) ->
                            Column(
                                modifier = Modifier.weight(1f)
                                    .clip(DefaultSkinShape.Control)
                                    .background(colors.surfaceMuted)
                                    .padding(12.dp),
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
                        if (pair.size == 1) Box(Modifier.weight(1f))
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
    colors: DefaultSkinColors,
    accessibilityPosition: String,
    onClick: () -> Unit,
) {
    DefaultSkinCard(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 112.dp)
            .semantics { stateDescription = accessibilityPosition },
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MangaCover.Book(
                data = item.coverUrl ?: item.sourceCover,
                fallbackData = listOf(item.sourceCover, item.sourceCover?.url),
                contentDescription = item.title,
                contentScale = ContentScale.Fit,
                modifier = Modifier.width(64.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = item.title,
                    color = colors.foreground,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        MR.strings.tsuzuki_profile_reading_checkpoint,
                        item.chapterDisplayNumber,
                    ),
                    color = colors.secondary,
                    style = MaterialTheme.typography.bodyMedium,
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
    val statusSummary = stringResource(
        MR.strings.tsuzuki_profile_tracking_summary,
        connectedTrackers.size,
        trackers.size,
    )
    Column(modifier = modifier) {
        ProfileSectionTitle(
            title = stringResource(MR.strings.tsuzuki_profile_tracking),
            modifier = Modifier.padding(bottom = 12.dp),
        )
        DefaultSkinCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (connectedTrackers.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        connectedTrackers.forEach { tracker ->
                            Text(
                                text = tracker.name,
                                modifier = Modifier.defaultSkinValuePill(colors.surfaceMuted),
                                color = colors.foreground,
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                }
                Text(
                    text = statusSummary,
                    modifier = Modifier.defaultSkinValuePill(colors.surfaceMuted),
                    color = colors.foreground,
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
