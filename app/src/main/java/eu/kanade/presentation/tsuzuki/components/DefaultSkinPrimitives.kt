package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.DefaultAmoledPalette
import eu.kanade.presentation.theme.LocalVisualAmoled
import eu.kanade.presentation.theme.LocalVisualPreset
import eu.kanade.presentation.theme.LocalWorkCardShape
import eu.kanade.presentation.theme.ambient.AmbientColorPolicy
import eu.kanade.presentation.theme.ambient.AmbientPalette
import eu.kanade.presentation.theme.ambient.LocalAmbientBackdropHosted
import eu.kanade.presentation.theme.ambient.LocalAmbientPalette
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Visibility
import mihon.icons.materialsymbols.rounded.VisibilityOff

/** Shared visual language for the approved Default Skin. */
@Immutable
data class DefaultSkinColors(
    val canvas: Color,
    val surface: Color,
    val surfaceMuted: Color,
    val foreground: Color,
    val secondary: Color,
    val outline: Color,
    val accent: Color,
    val onAccent: Color,
    val isAmoledDark: Boolean = false,
    val canvasGradient: List<Color> = emptyList(),
    val groupedSurfaceGradient: List<Color> = emptyList(),
    val surfaceElevated: Color = surfaceMuted,
    val surfaceOverlay: Color = surfaceMuted,
    val isProgressive: Boolean = false,
    val atmosphereHosted: Boolean = false,
) {
    val canvasContainer: Color get() = if (isProgressive) Color.Transparent else canvas
}

@Composable
fun defaultSkinColors(): DefaultSkinColors {
    val context = LocalContext.current
    val uiPreferences = remember(context) { context.appGraph.uiPreferences }
    val scheme = MaterialTheme.colorScheme
    val light = scheme.surface.luminance() > 0.5f
    val appTheme = (LocalVisualPreset.current ?: uiPreferences.appTheme.get()).supported()
    val amoled = LocalVisualAmoled.current ?: uiPreferences.themeDarkAmoled.get()
    val hosted = LocalAmbientBackdropHosted.current
    return remember(scheme, light, appTheme, amoled, hosted) {
        val base = defaultSkinPalette(isLight = light, appTheme = appTheme, scheme = scheme, amoled = amoled)
        if (appTheme == AppTheme.PROGRESSIVE_BLUR) {
            AmbientColorPolicy.applyTo(base, AmbientPalette(), light).copy(atmosphereHosted = hosted)
        } else {
            base
        }
    }
}

/** Neutral interface roles stay independent from the Ink/Paper brand identity. */
internal fun defaultSkinPalette(isLight: Boolean): DefaultSkinColors =
    if (isLight) {
        DefaultSkinColors(
            canvas = Color(0xFFF7F7F8),
            surface = Color(0xFFFFFFFF),
            surfaceMuted = Color(0xFFE8EAED),
            foreground = Color(0xFF17181A),
            secondary = Color(0xFF50565C),
            outline = Color(0xFFD6D9DC),
            accent = Color(0xFF17181A),
            onAccent = Color(0xFFFFFFFF),
        )
    } else {
        DefaultSkinColors(
            canvas = Color(0xFF0B0C0D),
            surface = Color(0xFF1C1E1F),
            surfaceMuted = Color(0xFF2B2D2E),
            foreground = Color(0xFFF5F5F5),
            secondary = Color(0xFFADB2B6),
            outline = Color(0xFF303234),
            accent = Color(0xFFF5F5F5),
            onAccent = Color(0xFF0B0C0D),
        )
    }

/** Both owned presets share the original neutral roles before their appearance policy is applied. */
@Suppress("UNUSED_PARAMETER")
internal fun defaultSkinPalette(
    isLight: Boolean,
    appTheme: AppTheme,
    scheme: ColorScheme,
    amoled: Boolean = false,
): DefaultSkinColors {
    val palette = defaultSkinPalette(isLight)
    if (isLight || !amoled) return palette
    return palette.copy(
        canvas = DefaultAmoledPalette.Canvas,
        surface = DefaultAmoledPalette.Surface,
        surfaceMuted = DefaultAmoledPalette.SurfaceMuted,
        surfaceElevated = DefaultAmoledPalette.SurfaceElevated,
        surfaceOverlay = DefaultAmoledPalette.SurfaceMuted,
        outline = DefaultAmoledPalette.Outline,
        isAmoledDark = true,
        groupedSurfaceGradient = listOf(DefaultAmoledPalette.SurfaceGradientStart, DefaultAmoledPalette.Surface),
    )
}

/** Only a viewport painter observes animated artwork colors; component materials remain stable. */
@Composable
internal fun Modifier.defaultSkinCanvas(colors: DefaultSkinColors): Modifier {
    if (colors.atmosphereHosted) return this
    if (!colors.isProgressive || colors.canvasGradient.isNotEmpty()) return drawSkinCanvas(colors)
    val palette = LocalAmbientPalette.current
    val resolved = remember(colors, palette) {
        AmbientColorPolicy.applyTo(colors, palette, light = colors.canvas.luminance() > 0.5f)
    }
    return drawSkinCanvas(resolved)
}

/** The caller owns geometry; only the canvas paint changes between presets. */
private fun Modifier.drawSkinCanvas(colors: DefaultSkinColors): Modifier =
    when {
        colors.canvasGradient.isEmpty() -> background(colors.canvas)
        else -> drawWithCache {
            val primary = colors.canvasGradient.first()
            val secondary = colors.canvasGradient[1]
            val firstRadius = if (colors.isAmoledDark) 0.82f else 1.02f
            val secondRadius = if (colors.isAmoledDark) 0.64f else 0.86f
            val firstField = Brush.radialGradient(
                colors = listOf(primary, primary.copy(alpha = 0f)),
                center = Offset(size.width * 0.18f, 0f),
                radius = (size.height * firstRadius).coerceAtLeast(1f),
            )
            val secondField = Brush.radialGradient(
                colors = listOf(secondary, secondary.copy(alpha = 0f)),
                center = Offset(size.width * 0.88f, size.height * 0.28f),
                radius = (size.height * secondRadius).coerceAtLeast(1f),
            )
            val fade = Brush.verticalGradient(
                0f to Color.Transparent,
                0.56f to Color.Transparent,
                0.76f to colors.canvas.copy(alpha = if (colors.isAmoledDark) 0.35f else 0.18f),
                0.92f to colors.canvas.copy(alpha = if (colors.isAmoledDark) 0.84f else 0.65f),
                1f to colors.canvas,
            )
            onDrawBehind {
                drawRect(colors.canvas)
                drawRect(firstField)
                drawRect(secondField)
                drawRect(fade)
            }
        }
    }

object DefaultSkinSpacing {
    val PageHorizontal = 20.dp
    val Section = 24.dp
    val Group = 12.dp
    val Row = 12.dp
    val SheetGap = 12.dp
    val ActionGap = 8.dp
}

object DefaultSkinShape {
    val Card: Shape = RoundedCornerShape(18.dp)
    val WorkCard: Shape
        @Composable get() = LocalWorkCardShape.current
    val Control = RoundedCornerShape(14.dp)
    val Pill = RoundedCornerShape(999.dp)
    val Action = Pill
    val Field = RoundedCornerShape(26.dp)
    val Sheet = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

    fun menu(progressive: Boolean): Shape = RoundedCornerShape(if (progressive) 22.dp else 16.dp)
}

/** Passive value emphasis, not an action or a selection control. */
internal fun Modifier.defaultSkinValuePill(color: Color): Modifier =
    background(color, DefaultSkinShape.Pill)
        .padding(horizontal = 12.dp, vertical = 6.dp)

@Composable
fun DefaultSkinPageTitle(text: String, modifier: Modifier = Modifier) {
    val colors = defaultSkinColors()
    Text(
        text = text,
        modifier = modifier,
        color = colors.foreground,
        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 28.sp, lineHeight = 34.sp),
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
fun DefaultSkinSectionLabel(text: String, modifier: Modifier = Modifier) {
    val colors = defaultSkinColors()
    Text(
        text = text.uppercase(),
        modifier = modifier,
        color = colors.secondary,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
fun DefaultSkinPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingContent: (@Composable RowScope.() -> Unit)? = null,
    minimumHeight: Dp = 48.dp,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
    legacyNative: Boolean = false,
) {
    val colors = defaultSkinColors()
    if (legacyNative && !colors.isProgressive) {
        Button(onClick = onClick, modifier = modifier, enabled = enabled) {
            leadingContent?.invoke(this)
            Text(text)
        }
        return
    }
    Button(
        onClick = onClick,
        modifier = modifier.heightIn(min = minimumHeight),
        enabled = enabled,
        contentPadding = contentPadding,
        shape = DefaultSkinShape.Action,
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.accent,
            contentColor = colors.onAccent,
            disabledContainerColor = colors.surfaceMuted,
            disabledContentColor = colors.secondary,
        ),
        elevation = ButtonDefaults.buttonElevation(defaultElevation = 0.dp, pressedElevation = 0.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            leadingContent?.invoke(this)
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
fun DefaultSkinSecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    compact: Boolean = true,
    legacyOutlined: Boolean = false,
) {
    val colors = defaultSkinColors()
    if (legacyOutlined && !colors.isProgressive) {
        OutlinedButton(onClick = onClick, modifier = modifier, enabled = enabled) {
            Text(text)
        }
        return
    }
    Surface(
        modifier = modifier
            .heightIn(min = if (compact) 48.dp else 52.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        shape = DefaultSkinShape.Action,
        color = if (compact || !enabled) colors.surfaceMuted else colors.surface,
        contentColor = if (enabled) colors.foreground else colors.secondary,
        border = if (compact || colors.isProgressive) null else BorderStroke(1.dp, colors.outline),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier.padding(
                horizontal = if (compact) 16.dp else 20.dp,
                vertical = if (compact) 10.dp else 14.dp,
            ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@Composable
fun DefaultSkinTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = defaultSkinColors()
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 10.dp),
            color = if (enabled) colors.foreground else colors.secondary.copy(alpha = 0.55f),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
fun DefaultSkinChoiceChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    horizontalContentPadding: Dp = 12.dp,
) {
    val colors = defaultSkinColors()
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.selected = selected },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier.heightIn(min = 32.dp),
            shape = DefaultSkinShape.Pill,
            color = if (selected) colors.accent else colors.surfaceMuted,
            contentColor = if (selected) colors.onAccent else colors.foreground,
            border = if (colors.isProgressive) {
                null
            } else {
                BorderStroke(1.dp, if (selected) colors.accent else colors.outline)
            },
            shadowElevation = 0.dp,
            tonalElevation = 0.dp,
        ) {
            Box(
                modifier = Modifier
                    .heightIn(min = 32.dp)
                    .padding(horizontal = horizontalContentPadding, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun DefaultSkinTag(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = defaultSkinColors()
    Surface(
        modifier = modifier,
        shape = DefaultSkinShape.Pill,
        color = colors.surfaceMuted,
        contentColor = colors.foreground,
        border = if (colors.isProgressive) null else BorderStroke(1.dp, colors.outline.copy(alpha = 0.8f)),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun DefaultSkinTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    supportingText: String? = null,
    showLabel: Boolean = true,
    placeholder: String? = null,
    inputModifier: Modifier = Modifier,
    errorMessage: String? = null,
    minLines: Int = 1,
    leadingContent: (@Composable () -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    val errorColor = MaterialTheme.colorScheme.error
    var focused by remember { mutableStateOf(false) }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (showLabel) {
            Text(
                text = label,
                color = if (errorMessage == null) colors.secondary else errorColor,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = DefaultSkinShape.Field,
            color = colors.surfaceMuted,
            border = if (colors.isProgressive && !focused && errorMessage == null) {
                null
            } else {
                BorderStroke(
                    if (focused) 2.dp else 1.dp,
                    when {
                        errorMessage != null -> errorColor
                        focused -> colors.foreground
                        else -> colors.outline
                    },
                )
            },
            shadowElevation = 0.dp,
            tonalElevation = 0.dp,
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = inputModifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .onFocusChanged { focused = it.isFocused }
                    .semantics {
                        contentDescription = label
                        errorMessage?.let { error(it) }
                    },
                singleLine = singleLine,
                minLines = if (singleLine) 1 else minLines,
                keyboardOptions = keyboardOptions,
                visualTransformation = visualTransformation,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.foreground),
                cursorBrush = SolidColor(colors.foreground),
                decorationBox = { innerTextField ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        leadingContent?.invoke()
                        Box(modifier = Modifier.weight(1f)) {
                            if (value.isEmpty() && placeholder != null) {
                                Text(placeholder, color = colors.secondary, style = MaterialTheme.typography.bodyLarge)
                            }
                            innerTextField()
                        }
                    }
                },
            )
        }
        (errorMessage ?: supportingText)?.takeIf(String::isNotBlank)?.let {
            Text(
                text = it,
                color = if (errorMessage == null) colors.secondary else errorColor,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
fun DefaultSkinFormField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    error: String? = null,
    isPassword: Boolean = false,
    passwordVisible: Boolean = false,
    passwordToggleLabel: String? = null,
    onTogglePassword: () -> Unit = {},
) {
    val colors = defaultSkinColors()
    val errorColor = MaterialTheme.colorScheme.error
    var focused by remember { mutableStateOf(false) }
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            color = if (error == null) colors.secondary else errorColor,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            shape = DefaultSkinShape.Field,
            color = colors.surface,
            contentColor = colors.foreground,
            border = if (colors.isProgressive && !focused && error == null) {
                null
            } else {
                BorderStroke(
                    if (focused || error != null) 2.dp else 1.dp,
                    when {
                        error != null -> errorColor
                        focused -> colors.foreground
                        else -> colors.outline
                    },
                )
            },
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier.padding(start = 16.dp, end = if (isPassword) 4.dp else 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .padding(vertical = 12.dp)
                        .onFocusChanged { focused = it.isFocused }
                        .semantics {
                            contentDescription = label
                            if (error != null) this.error(error)
                        },
                    enabled = enabled,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.foreground),
                    cursorBrush = SolidColor(colors.foreground),
                    keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                    visualTransformation = if (isPassword && !passwordVisible) {
                        PasswordVisualTransformation()
                    } else {
                        VisualTransformation.None
                    },
                )
                if (isPassword && passwordToggleLabel != null) {
                    IconButton(
                        onClick = onTogglePassword,
                        modifier = Modifier.size(48.dp),
                        enabled = enabled,
                    ) {
                        Icon(
                            imageVector = if (passwordVisible) {
                                MaterialSymbols.Rounded.VisibilityOff
                            } else {
                                MaterialSymbols.Rounded.Visibility
                            },
                            contentDescription = passwordToggleLabel,
                            tint = if (enabled) colors.foreground else colors.secondary,
                        )
                    }
                }
            }
        }
        error?.let {
            Text(
                text = it,
                color = errorColor,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .padding(start = 4.dp),
            )
        }
    }
}

@Composable
fun DefaultSkinCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    selected: Boolean = false,
    shape: Shape = DefaultSkinShape.Card,
    content: @Composable () -> Unit,
) {
    val clickableModifier = if (onClick == null) {
        Modifier
    } else {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Button,
            onClick = onClick,
        )
    }
    DefaultSkinCardSurface(
        modifier = modifier.then(clickableModifier),
        selected = selected,
        outlineAlpha = if (selected) 1f else null,
        shape = shape,
        content = content,
    )
}

@Composable
fun DefaultSkinNavigationRow(
    title: String,
    subtitle: String?,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    trailing: @Composable (RowScope.() -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    DefaultSkinCard(
        modifier = modifier.fillMaxWidth(),
        onClick = onClick,
        selected = selected,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 68.dp)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .background(colors.surfaceMuted, DefaultSkinShape.Control),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.material3.Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.foreground,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    color = colors.foreground,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                subtitle?.takeIf(String::isNotBlank)?.let {
                    Text(
                        text = it,
                        color = colors.secondary,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            trailing?.invoke(this)
        }
    }
}
