package eu.kanade.presentation.theme.ambient

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.LocalVisualPreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph

private const val SAMPLE_SIZE = 24
private const val MAX_WORKS = 6
private const val MAX_CACHE_ENTRIES = 96

internal val LocalAmbientPalette = compositionLocalOf { AmbientPalette() }
internal val LocalAmbientBackdropHosted = staticCompositionLocalOf { false }
internal val LocalAmbientArtworkState = staticCompositionLocalOf<AmbientArtworkState?> { null }
internal val LocalAmbientNavigationSink = staticCompositionLocalOf<((AmbientPalette) -> Unit)?> { null }
private val LocalAmbientContextStore = staticCompositionLocalOf<AmbientContextStore?> { null }

@Composable
internal fun activeVisualPreset(): AppTheme =
    LocalVisualPreset.current ?: LocalContext.current.appGraph.uiPreferences.appTheme.get()

/** One bounded collection of artwork samples for a semantic screen, not for each scroll position. */
internal class AmbientArtworkState(
    private val onlyArtworkKey: String? = null,
    private val priorityArtworkKeys: Set<String> = emptySet(),
) {
    private val samples = linkedMapOf<String, List<Color>>()
    private val pending = mutableSetOf<String>()
    private var preferredArtworkKey: String? = null
    var palette by mutableStateOf(AmbientPalette())
        private set

    fun reserve(key: String): Boolean {
        if (onlyArtworkKey != null && key != onlyArtworkKey) return false
        if (key in samples || key in pending || samples.size + pending.size >= MAX_WORKS) return false
        if (key !in priorityArtworkKeys) {
            val ordinaryCount = samples.keys.count { it !in priorityArtworkKeys } +
                pending.count { it !in priorityArtworkKeys }
            if (ordinaryCount >= (MAX_WORKS - priorityArtworkKeys.size).coerceAtLeast(0)) return false
        }
        pending += key
        return true
    }

    fun complete(key: String, colors: List<Color>) {
        if (!pending.remove(key) || colors.isEmpty()) return
        samples[key] = colors
        updatePalette()
    }

    fun preferArtwork(key: String?) {
        if (preferredArtworkKey == key) return
        preferredArtworkKey = key
        updatePalette()
    }

    private fun updatePalette() {
        val preferred = preferredArtworkKey?.let { samples[it] }
        palette = composeAmbientPalette(preferred ?: samples.values.flatten())
    }

    fun cancel(key: String) {
        pending.remove(key)
    }
}

/** A small bounded cache stores only colors, never bitmaps or provider records. */
internal object AmbientArtworkCache {
    private val entries = LinkedHashMap<Any, List<Color>>(MAX_CACHE_ENTRIES, 0.75f, true)

    suspend fun colors(key: Any?, bitmap: Bitmap?): List<Color> = withContext(Dispatchers.Default) {
        if (key != null) synchronized(entries) { entries[key] }?.let { return@withContext it }
        val colors = bitmap?.let(::sampleBitmap).orEmpty()
        if (key != null && colors.isNotEmpty()) {
            synchronized(entries) {
                entries[key] = colors
                while (entries.size > MAX_CACHE_ENTRIES) entries.remove(entries.keys.first())
            }
        }
        colors
    }
}

private fun sampleBitmap(source: Bitmap): List<Color> {
    var scaled: Bitmap? = null
    var readable: Bitmap? = null
    return try {
        val sample = Bitmap.createScaledBitmap(source, SAMPLE_SIZE, SAMPLE_SIZE, true)
        scaled = sample
        val software = if (Build.VERSION.SDK_INT >= 26 && sample.config == Bitmap.Config.HARDWARE) {
            sample.copy(Bitmap.Config.ARGB_8888, false) ?: return emptyList()
        } else {
            sample
        }
        readable = software
        val pixels = IntArray(SAMPLE_SIZE * SAMPLE_SIZE)
        software.getPixels(pixels, 0, SAMPLE_SIZE, 0, 0, SAMPLE_SIZE, SAMPLE_SIZE)
        extractAmbientColors(pixels)
    } catch (_: IllegalArgumentException) {
        emptyList()
    } catch (_: IllegalStateException) {
        emptyList()
    } finally {
        readable?.takeIf { it !== source && it !== scaled }?.recycle()
        scaled?.takeIf { it !== source }?.recycle()
    }
}

/** Quantize pixels, discard near-neutral colors, and retain distinct frequent hues. */
internal fun extractAmbientColors(pixels: IntArray): List<Color> {
    val buckets = mutableMapOf<Int, Int>()
    for (pixel in pixels) {
        if ((pixel ushr 24) < 192) continue
        val r = pixel ushr 16 and 255
        val g = pixel ushr 8 and 255
        val b = pixel and 255
        val high = maxOf(r, g, b)
        val low = minOf(r, g, b)
        if (high < 45 || high - low < 35) continue
        val bucket = (r / 32 shl 6) or (g / 32 shl 3) or (b / 32)
        buckets[bucket] = (buckets[bucket] ?: 0) + 1
    }
    return buckets.entries.sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key })
        .take(8)
        .map { (bucket, _) ->
            Color(
                red = ((bucket shr 6 and 7) * 32 + 16) / 255f,
                green = ((bucket shr 3 and 7) * 32 + 16) / 255f,
                blue = ((bucket and 7) * 32 + 16) / 255f,
            )
        }
        .let { colors -> distinctAmbientColors(colors, 2) }
}

private fun distinctAmbientColors(colors: List<Color>, limit: Int): List<Color> {
    val selected = mutableListOf<Color>()
    for (color in colors) {
        if (selected.none { other ->
                kotlin.math.abs(color.red - other.red) +
                    kotlin.math.abs(color.green - other.green) +
                    kotlin.math.abs(color.blue - other.blue) < 0.45f
            }
        ) {
            selected += color
            if (selected.size == limit) break
        }
    }
    return selected
}

internal fun composeAmbientPalette(colors: List<Color>): AmbientPalette {
    val ranked = colors.groupingBy { it }.eachCount().entries
        .sortedWith(compareByDescending<Map.Entry<Color, Int>> { it.value }.thenBy { it.key.value })
        .map { it.key }
    val selected = distinctAmbientColors(ranked, 2)
    val primary = selected.firstOrNull() ?: Color.Transparent
    return AmbientPalette(primary, selected.getOrNull(1) ?: primary)
}

/** Appearance-only composition scope. Never introduces a second layout or requests artwork. */
@Composable
internal fun AmbientArtworkScope(
    contextKey: Any?,
    isolated: Boolean = false,
    onlyArtworkKey: String? = null,
    priorityArtworkKeys: Set<String> = emptySet(),
    content: @Composable () -> Unit,
) {
    val enabled = activeVisualPreset() == AppTheme.PROGRESSIVE_BLUR
    val sink = if (isolated) null else LocalAmbientNavigationSink.current
    val store = if (isolated) null else LocalAmbientContextStore.current
    val state = if (enabled) {
        remember(contextKey, store, onlyArtworkKey, priorityArtworkKeys) {
            store?.stateFor(contextKey, priorityArtworkKeys) ?: AmbientArtworkState(onlyArtworkKey, priorityArtworkKeys)
        }
    } else {
        null
    }
    val target = state?.palette ?: AmbientPalette()
    val palette = if (enabled) {
        key(state) {
            val primary by animateColorAsState(target.primary, tween(400), label = "ambient-primary")
            val secondary by animateColorAsState(target.secondary, tween(400), label = "ambient-secondary")
            AmbientPalette(primary, secondary)
        }
    } else {
        AmbientPalette()
    }
    SideEffect { if (enabled) sink?.invoke(palette) }
    CompositionLocalProvider(
        LocalAmbientArtworkState provides state,
        LocalAmbientPalette provides palette,
        content = content,
    )
}

/** Keep only the active semantic context per tab, including when its content leaves composition. */
internal class AmbientContextStore {
    private var current: Pair<Any?, AmbientArtworkState>? = null

    fun stateFor(key: Any?, priorityArtworkKeys: Set<String> = emptySet()): AmbientArtworkState {
        current?.takeIf { it.first == key }?.let { return it.second }
        return AmbientArtworkState(priorityArtworkKeys = priorityArtworkKeys).also { current = key to it }
    }
}

/** Separate palettes for root tabs prevent an outgoing transition from recoloring the new tab. */
internal class AmbientNavigationState {
    private val palettes = mutableStateMapOf<Any, AmbientPalette>()
    private val contexts = mutableMapOf<Any, AmbientContextStore>()

    fun contextStore(tab: Any): AmbientContextStore = contexts.getOrPut(tab) { AmbientContextStore() }

    fun palette(tab: Any): AmbientPalette = palettes[tab] ?: AmbientPalette()
    fun update(tab: Any, palette: AmbientPalette) {
        if (palettes[tab] != palette) palettes[tab] = palette
    }
}

@Composable
internal fun AmbientTabScope(state: AmbientNavigationState, tab: Any, content: @Composable () -> Unit) {
    val store = remember(state, tab) { state.contextStore(tab) }
    val sink: (AmbientPalette) -> Unit = remember(state, tab) { { palette -> state.update(tab, palette) } }
    CompositionLocalProvider(
        LocalAmbientContextStore provides store,
        LocalAmbientPalette provides state.palette(tab),
        LocalAmbientNavigationSink provides sink,
        content = content,
    )
}
