package eu.kanade.presentation.tsuzuki.collections

import android.content.Context
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil3.decode.BitmapFactoryDecoder
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.gif.repeatCount
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.crossfade
import eu.kanade.presentation.manga.components.MangaCoverFrame
import eu.kanade.presentation.manga.components.MangaCoverLoadEvent
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.tachiyomi.data.tsuzuki.collections.CollectionArtworkStore
import eu.kanade.tachiyomi.data.tsuzuki.collections.isCollectionGif
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.io.File

internal data class CollectionArtworkPicker(
    val assetId: String?,
    val busy: Boolean,
    val failed: Boolean,
    val choose: () -> Unit,
    val remove: () -> Unit,
)

@Composable
internal fun rememberCollectionArtworkPicker(initial: String?): CollectionArtworkPicker {
    val context = LocalContext.current
    val store = remember(context) { CollectionArtworkStore(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var assetId by rememberSaveable(initial) { mutableStateOf(initial) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !busy) {
            busy = true
            failed = false
            scope.launch {
                try {
                    assetId = store.importImage(uri)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    failed = true
                } finally {
                    busy = false
                }
            }
        }
    }
    return CollectionArtworkPicker(
        assetId = assetId,
        busy = busy,
        failed = failed,
        choose = { launcher.launch("image/*") },
        remove = {
            assetId = null
            failed = false
        },
    )
}

@Composable
internal fun rememberCollectionArtworkFile(assetId: String?): File? {
    val context = LocalContext.current
    return remember(context, assetId) {
        CollectionArtworkStore(context.applicationContext).fileFor(assetId)
    }
}

@Composable
internal fun CollectionArtworkImage(
    file: File,
    modifier: Modifier = Modifier,
    onLoadEvent: ((MangaCoverLoadEvent) -> Unit)? = null,
) {
    key(file) {
        val gif by produceState<Boolean?>(initialValue = null, file) {
            value = withContext(Dispatchers.IO) { isCollectionGif(file) }
        }
        val context = LocalContext.current
        val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
        var visible by remember { mutableStateOf(false) }
        val animate = visible && lifecycleState.isAtLeast(Lifecycle.State.STARTED)
        val request = remember(context, file, gif, animate) {
            if (gif == true) collectionGifRequest(context, file, animate) else file
        }
        val artworkModifier = modifier.onGloballyPositioned { coordinates ->
            val bounds = coordinates.boundsInWindow()
            visible = bounds.width > 0f && bounds.height > 0f
        }
        if (gif == null) {
            Box(artworkModifier)
        } else {
            MangaCoverFrame(
                data = request,
                contentDescription = null,
                modifier = artworkModifier,
                shape = DefaultSkinShape.Card,
                contentScale = ContentScale.Crop,
                onLoadEvent = onLoadEvent,
            )
        }
    }
}

/** Animated requests own their drawable; invisible/background artwork uses a cached still frame. */
internal fun collectionGifRequest(context: Context, file: File, animate: Boolean): ImageRequest {
    return ImageRequest.Builder(context)
        .data(file)
        .crossfade(false)
        .memoryCacheKeyExtra("collection-gif-mode", if (animate) "animated" else "still")
        .apply {
            if (animate) {
                decoderFactory(
                    if (Build.VERSION.SDK_INT >= 28) {
                        AnimatedImageDecoder.Factory()
                    } else {
                        GifDecoder.Factory()
                    },
                )
                repeatCount(-1)
                memoryCachePolicy(CachePolicy.DISABLED)
            } else {
                decoderFactory(BitmapFactoryDecoder.Factory())
            }
        }
        .build()
}

@Composable
internal fun CollectionArtworkEditor(picker: CollectionArtworkPicker) {
    val colors = defaultSkinColors()
    val file = rememberCollectionArtworkFile(picker.assetId)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        EditorSectionLabel(stringResource(MR.strings.tsuzuki_collection_cover_label))
        file?.let { CollectionArtworkImage(it, Modifier.fillMaxWidth().height(132.dp)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DefaultSkinSecondaryButton(
                text = stringResource(MR.strings.tsuzuki_collection_cover_choose),
                onClick = picker.choose,
                enabled = !picker.busy,
                modifier = Modifier.weight(1f),
            )
            if (picker.assetId != null) {
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_collection_cover_remove),
                    onClick = picker.remove,
                    enabled = !picker.busy,
                )
            }
        }
        if (picker.busy || picker.failed) {
            Text(
                text = stringResource(
                    if (picker.busy) {
                        MR.strings.tsuzuki_collection_cover_loading
                    } else {
                        MR.strings.tsuzuki_collection_cover_error
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
            )
        }
    }
}
