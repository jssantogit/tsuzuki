package eu.kanade.presentation.tsuzuki.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldLayout
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldState
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffoldValue
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import dev.chrisbanes.haze.rememberHazeState
import eu.kanade.presentation.theme.ambient.LocalAmbientBackdropHosted
import eu.kanade.presentation.theme.ambient.LocalProgressiveBackdrop
import eu.kanade.presentation.theme.ambient.LocalProgressiveNavigationInset
import eu.kanade.presentation.theme.ambient.ProgressiveBackdropRole
import eu.kanade.presentation.theme.ambient.ProgressiveNavigationFadeHeight
import eu.kanade.presentation.theme.ambient.progressiveBackdrop
import eu.kanade.presentation.theme.ambient.progressiveBackdropSource
import eu.kanade.presentation.theme.ambient.progressiveNavigationDockTint
import eu.kanade.presentation.theme.ambient.progressiveNavigationScrim
import kotlin.math.roundToInt

@Composable
fun TsuzukiRootNavigationScaffold(
    navigationSuiteType: NavigationSuiteType,
    state: NavigationSuiteScaffoldState,
    navigationItems: @Composable (Modifier) -> Unit,
    content: @Composable () -> Unit,
) {
    val rail = navigationSuiteType == NavigationSuiteType.NavigationRail
    val insets = if (rail) NavigationRailDefaults.windowInsets else NavigationBarDefaults.windowInsets
    var navigationBarHeight by remember { mutableIntStateOf(0) }
    val colors = defaultSkinColors()
    val preview = remember { RootNavigationPreview() }

    val overlay = colors.isProgressive && !rail
    val backdrop = if (overlay) rememberHazeState() else null
    val navigation: @Composable () -> Unit = {
        if (rail) {
            NavigationRail(containerColor = colors.surface) {
                Column(
                    modifier = Modifier.weight(1f).selectableGroup().rootNavigationGesture(preview),
                    verticalArrangement = Arrangement.Center,
                ) {
                    CompositionLocalProvider(LocalRootNavigationPreview provides preview) {
                        navigationItems(Modifier)
                    }
                }
            }
        } else {
            val navigationShape = if (overlay) {
                CircleShape
            } else {
                RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
            }
            Surface(
                modifier = Modifier.onSizeChanged { navigationBarHeight = it.height }
                    .then(
                        if (overlay) {
                            Modifier.windowInsetsPadding(insets)
                                .padding(horizontal = 16.dp)
                                .padding(bottom = 8.dp)
                                .testTag("progressive_navigation_surface")
                                .clip(navigationShape)
                                .background(progressiveNavigationDockTint(colors), navigationShape)
                        } else {
                            Modifier
                        },
                    ),
                // The same thin material as ordinary cards, over the continuous scroll backdrop.
                color = colors.surface,
                shape = navigationShape,
                shadowElevation = 0.dp,
                tonalElevation = 0.dp,
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth()
                        .then(if (overlay) Modifier else Modifier.windowInsetsPadding(insets))
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Row(
                        modifier = Modifier
                            .widthIn(max = if (overlay) 480.dp else ROOT_NAVIGATION_GROUP_WIDTH.dp)
                            .fillMaxWidth()
                            .selectableGroup()
                            .drawBehind {
                                val x = preview.indicatorCenterX() ?: return@drawBehind
                                val width = 58.dp.toPx().coerceAtMost(size.width)
                                val height = 36.dp.toPx().coerceAtMost(size.height)
                                drawRoundRect(
                                    color = colors.surfaceMuted,
                                    topLeft = Offset(x - width / 2f, (size.height - height) / 2f),
                                    size = Size(width, height),
                                    cornerRadius = CornerRadius(height / 2f),
                                )
                            }
                            .rootNavigationGesture(preview),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompositionLocalProvider(LocalRootNavigationPreview provides preview) {
                            navigationItems(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
    val visible = state.targetValue != NavigationSuiteScaffoldValue.Hidden
    val visibility = remember { MutableTransitionState(visible) }
    visibility.targetState = visible
    val reserveNavigation = if (overlay && (visibility.currentState || visibility.targetState)) {
        navigationBarHeight
    } else {
        0
    }
    val navigationInset = with(LocalDensity.current) { reserveNavigation.toDp() }
    val body: @Composable () -> Unit = {
        val consumedInsets = if (state.currentValue == NavigationSuiteScaffoldValue.Hidden && !state.isAnimating) {
            WindowInsets(0, 0, 0, 0)
        } else if (rail) {
            insets.only(WindowInsetsSides.Start)
        } else {
            WindowInsets(bottom = navigationBarHeight)
        }
        Box(Modifier.consumeWindowInsets(consumedInsets)) {
            CompositionLocalProvider(
                LocalAmbientBackdropHosted provides colors.isProgressive,
                LocalProgressiveBackdrop provides if (overlay) backdrop else null,
                LocalProgressiveNavigationInset provides navigationInset,
            ) {
                content()
            }
        }
    }
    Surface(
        modifier = if (colors.isProgressive && !overlay) Modifier.defaultSkinCanvas(colors) else Modifier,
        color = colors.canvasContainer,
        contentColor = colors.foreground,
    ) {
        if (overlay) {
            Box(Modifier.fillMaxSize()) {
                // Record only content. The overlaid navigation is never part of its own source.
                Box(
                    Modifier.fillMaxSize()
                        .progressiveBackdropSource(colors, backdrop)
                        .defaultSkinCanvas(colors),
                ) {
                    body()
                }
                AnimatedVisibility(
                    visibleState = visibility,
                    modifier = Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically { it },
                    exit = slideOutVertically { it },
                ) {
                    CompositionLocalProvider(LocalProgressiveBackdrop provides backdrop) {
                        val barHeight = with(LocalDensity.current) { navigationBarHeight.toDp() }
                        val effectHeight = barHeight + ProgressiveNavigationFadeHeight
                        Box(
                            // Let the dock measure its full natural height even on its first layout.
                            modifier = Modifier.heightIn(min = effectHeight),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            // One continuous backdrop extends behind the rounded surface and its corners.
                            // Only the measured navigation bar reserves scroll space.
                            if (barHeight > 0.dp) {
                                Box(
                                    Modifier.fillMaxWidth()
                                        .height(effectHeight)
                                        .testTag("progressive_navigation_field")
                                        .progressiveBackdrop(
                                            colors,
                                            backdrop,
                                            ProgressiveBackdropRole.NAVIGATION,
                                        ),
                                )
                                // Draw contrast independently of Haze, over its entire continuous field.
                                Box(
                                    Modifier.fillMaxWidth()
                                        .height(effectHeight)
                                        .progressiveNavigationScrim(colors),
                                )
                            }
                            navigation()
                        }
                    }
                }
            }
        } else {
            NavigationSuiteScaffoldLayout(
                navigationSuiteType = navigationSuiteType,
                state = state,
                navigationSuite = navigation,
                content = body,
            )
        }
    }
}

@Composable
fun TsuzukiRootNavigationItem(
    selected: Boolean,
    rail: Boolean,
    icon: Painter,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = defaultSkinColors()
    val preview = LocalRootNavigationPreview.current
    val key = remember { Any() }
    val visible = preview?.active == key
    val movingIndicator = !rail && preview?.active != null
    val foreground by animateColorAsState(
        targetValue = if (visible || (selected && !movingIndicator)) colors.foreground else colors.secondary,
        label = "rootNavigationForeground",
    )
    val indicatorColor by animateColorAsState(
        targetValue = if (selected) colors.surfaceMuted else Color.Transparent,
        label = "rootNavigationIndicatorColor",
    )
    SideEffect {
        preview?.updateAction(key, onClick)
    }
    DisposableEffect(preview, key) {
        onDispose { preview?.remove(key) }
    }

    Box(
        modifier = modifier
            .then(if (rail) Modifier.size(width = 72.dp, height = 60.dp) else Modifier.heightIn(min = 60.dp))
            .onGloballyPositioned { preview?.updateBounds(key, it.boundsInRoot()) }
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(width = 58.dp, height = 36.dp)
                .then(if (movingIndicator) Modifier else Modifier.background(indicatorColor, DefaultSkinShape.Pill)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painter = icon, contentDescription = null, modifier = Modifier.size(24.dp), tint = foreground)
        }
        if (visible) {
            val offset = with(LocalDensity.current) {
                if (rail) {
                    IntOffset(76.dp.roundToPx(), 0)
                } else {
                    IntOffset(preview?.tooltipOffsetX(key)?.roundToInt() ?: 0, -48.dp.roundToPx())
                }
            }
            Popup(
                alignment = if (rail) Alignment.CenterStart else Alignment.TopCenter,
                offset = offset,
                properties = PopupProperties(
                    focusable = false,
                    dismissOnBackPress = false,
                    dismissOnClickOutside = false,
                ),
            ) {
                Surface(
                    modifier = if (colors.isProgressive) {
                        Modifier.clip(DefaultSkinShape.Pill).progressiveBackdrop(
                            colors,
                            LocalProgressiveBackdrop.current,
                            ProgressiveBackdropRole.MENU,
                        )
                    } else {
                        Modifier
                    },
                    shape = DefaultSkinShape.Pill,
                    color = if (colors.isProgressive) Color.Transparent else colors.surfaceMuted,
                    contentColor = colors.foreground,
                    shadowElevation = 4.dp,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(painter = icon, contentDescription = null, modifier = Modifier.size(20.dp))
                        Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                }
            }
        }
    }
}

private const val ROOT_NAVIGATION_GROUP_WIDTH = 288

private val LocalRootNavigationPreview = compositionLocalOf<RootNavigationPreview?> { null }

private class RootNavigationPreview {
    var active by mutableStateOf<Any?>(null)
    var pointer by mutableStateOf<Offset?>(null)
    var origin = Offset.Zero
    private val bounds = mutableMapOf<Any, Rect>()
    private val actions = mutableMapOf<Any, () -> Unit>()

    fun updateBounds(key: Any, rect: Rect) {
        bounds[key] = rect
    }

    fun updateAction(key: Any, action: () -> Unit) {
        actions[key] = action
    }

    fun remove(key: Any) {
        bounds.remove(key)
        actions.remove(key)
        if (active == key) active = null
    }

    fun target(position: Offset): Any? = rootNavigationHitTarget(position + origin, bounds)

    fun indicatorCenterX(): Float? {
        if (active == null) return null
        val position = pointer ?: return null
        val centers = bounds.values.map { it.center.x - origin.x }
        if (centers.isEmpty()) return null
        return position.x.coerceIn(centers.min(), centers.max())
    }

    fun tooltipOffsetX(key: Any): Float {
        val center = indicatorCenterX() ?: return 0f
        val itemCenter = bounds[key]?.center?.x ?: return 0f
        return center + origin.x - itemCenter
    }

    fun select(key: Any?) {
        if (key != null) actions[key]?.invoke()
    }
}

internal fun <T> rootNavigationHitTarget(position: Offset, bounds: Map<T, Rect>): T? =
    bounds.entries.firstOrNull { (_, rect) -> rect.contains(position) }?.key

private fun Modifier.rootNavigationGesture(preview: RootNavigationPreview): Modifier =
    onGloballyPositioned { preview.origin = it.positionInRoot() }
        .pointerInput(preview) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val initial = preview.target(down.position) ?: return@awaitEachGesture
                if (down.isConsumed) return@awaitEachGesture
                down.consume()
                preview.pointer = down.position
                preview.active = initial
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                        val target = preview.target(change.position)
                        preview.pointer = change.position
                        preview.active = target
                        change.consume()
                        if (!change.pressed) {
                            preview.select(target)
                            break
                        }
                    }
                } finally {
                    preview.pointer = null
                    preview.active = null
                }
            }
        }
