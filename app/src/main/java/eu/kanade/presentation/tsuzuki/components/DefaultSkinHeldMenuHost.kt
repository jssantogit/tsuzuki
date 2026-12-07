package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import dev.chrisbanes.haze.rememberHazeState
import eu.kanade.presentation.theme.ambient.LocalProgressiveBackdrop
import eu.kanade.presentation.theme.ambient.LocalProgressiveNavigationInset
import eu.kanade.presentation.theme.ambient.progressiveBackdropSource

internal data class DefaultSkinHeldAction(
    val title: String,
    val icon: ImageVector?,
    val onClick: () -> Unit,
)

private data class DefaultSkinHeldRequest(
    val origin: HeldItem,
    val onOpen: () -> Unit,
    val actions: List<DefaultSkinHeldAction>,
)

private val LocalDefaultSkinHeldMenu = compositionLocalOf<((DefaultSkinHeldRequest) -> Unit)?> { null }

/** Port of Aria's held-item interaction; the actual item stays in its original page. */
@Composable
internal fun DefaultSkinHeldMenuHost(content: @Composable () -> Unit) {
    var active by remember { mutableStateOf<DefaultSkinHeldRequest?>(null) }
    val colors = defaultSkinColors()
    var menuPresent by remember { mutableStateOf(false) }
    val inheritedBackdrop = LocalProgressiveBackdrop.current
    // A nested held menu needs its own capture only while visible; independent routes
    // also expose a source for their window-level menus and dialogs.
    val capture = colors.isProgressive && (inheritedBackdrop == null || active != null || menuPresent)
    val backdrop = if (capture) rememberHazeState() else null
    val openMenu: (DefaultSkinHeldRequest) -> Unit = { request ->
        active?.origin?.releaseLift()
        active = request
    }
    fun activate(request: DefaultSkinHeldRequest, action: () -> Unit) {
        if (active === request) {
            active = null
            action()
        }
    }
    CompositionLocalProvider(LocalDefaultSkinHeldMenu provides openMenu) {
        Box(Modifier.fillMaxSize()) {
            if (colors.isProgressive) {
                Box(Modifier.fillMaxSize().progressiveBackdropSource(colors, backdrop)) {
                    CompositionLocalProvider(LocalProgressiveBackdrop provides (inheritedBackdrop ?: backdrop)) {
                        content()
                    }
                }
            } else {
                content()
            }
            CompositionLocalProvider(LocalProgressiveBackdrop provides backdrop) {
                HeldContextMenu(
                    item = active,
                    held = active?.origin,
                    onDismiss = { active = null },
                    onPreviewClick = { request -> activate(request, request.onOpen) },
                    bottomChromeClearance = LocalProgressiveNavigationInset.current,
                    onPresenceChanged = { menuPresent = it },
                ) { request ->
                    request.actions.forEach { action ->
                        DefaultSkinContextMenuItem(
                            title = action.title,
                            icon = action.icon,
                            onClick = { activate(request, action.onClick) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun Modifier.defaultSkinHeldMenuClickable(
    onClick: () -> Unit,
    longClickLabel: String?,
    actions: List<DefaultSkinHeldAction>,
): Modifier {
    val open = LocalDefaultSkinHeldMenu.current
    if (actions.isEmpty() || open == null) {
        return clickable(role = Role.Button, onClick = onClick)
    }
    return longPressMenuClickable(
        onClick = onClick,
        onLongClick = {
            LongPressOrigin.consume()?.let { origin ->
                open(DefaultSkinHeldRequest(origin, onClick, actions))
            }
        },
        longClickLabel = longClickLabel,
    )
}
