package eu.kanade.presentation.manga.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import eu.kanade.presentation.util.rememberResourceBitmapPainter
import eu.kanade.tachiyomi.R

sealed interface MangaCoverLoadEvent {
    data class Attempt(val candidateIndex: Int, val candidateCount: Int, val requestDataPresent: Boolean) :
        MangaCoverLoadEvent
    data class Failed(val candidateIndex: Int, val willFallback: Boolean) : MangaCoverLoadEvent
    data class Succeeded(val candidateIndex: Int) : MangaCoverLoadEvent
}

enum class MangaCover(val ratio: Float) {
    Square(1f / 1f),
    Book(2f / 3f),
    ;

    @Composable
    operator fun invoke(
        data: Any?,
        fallbackData: List<Any?> = emptyList(),
        modifier: Modifier = Modifier,
        contentDescription: String = "",
        shape: Shape = MaterialTheme.shapes.extraSmall,
        onClick: (() -> Unit)? = null,
        onLoadEvent: ((MangaCoverLoadEvent) -> Unit)? = null,
        disableImageCache: Boolean = false,
        contentScale: ContentScale = ContentScale.Crop,
    ) {
        MangaCoverFrame(
            data = data,
            fallbackData = fallbackData,
            modifier = modifier.aspectRatio(ratio),
            contentDescription = contentDescription,
            shape = shape,
            onClick = onClick,
            onLoadEvent = onLoadEvent,
            disableImageCache = disableImageCache,
            contentScale = contentScale,
        )
    }
}

/** Draws cover artwork into bounds owned by the caller, without imposing an aspect ratio. */
@Composable
internal fun MangaCoverFrame(
    data: Any?,
    fallbackData: List<Any?> = emptyList(),
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    shape: Shape = MaterialTheme.shapes.extraSmall,
    onClick: (() -> Unit)? = null,
    onLoadEvent: ((MangaCoverLoadEvent) -> Unit)? = null,
    disableImageCache: Boolean = false,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val candidates = remember(data, fallbackData) {
        coverCandidates(data, fallbackData)
    }
    var candidateIndex by remember(candidates) { mutableIntStateOf(0) }
    val errorPainter = rememberResourceBitmapPainter(id = R.drawable.cover_error)
    val currentCandidate = candidates.getOrNull(candidateIndex)
    val context = LocalContext.current
    val imageModel = remember(currentCandidate, disableImageCache, context) {
        if (disableImageCache && currentCandidate != null) {
            ImageRequest.Builder(context)
                .data(currentCandidate)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.DISABLED)
                .networkCachePolicy(CachePolicy.DISABLED)
                .build()
        } else {
            currentCandidate
        }
    }
    remember(candidateIndex, candidates, onLoadEvent) {
        onLoadEvent?.invoke(
            MangaCoverLoadEvent.Attempt(
                candidateIndex = candidateIndex,
                candidateCount = candidates.size,
                requestDataPresent = currentCandidate != null,
            ),
        )
        Unit
    }

    AsyncImage(
        model = imageModel,
        placeholder = ColorPainter(CoverPlaceholderColor),
        error = errorPainter,
        fallback = errorPainter,
        onError = {
            val willFallback = candidateIndex < candidates.lastIndex
            onLoadEvent?.invoke(MangaCoverLoadEvent.Failed(candidateIndex, willFallback))
            if (willFallback) {
                candidateIndex += 1
            }
        },
        onSuccess = {
            onLoadEvent?.invoke(MangaCoverLoadEvent.Succeeded(candidateIndex))
        },
        contentDescription = contentDescription,
        modifier = modifier
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        role = Role.Button,
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            ),
        contentScale = contentScale,
    )
}

private val CoverPlaceholderColor = Color(0x1F888888)

internal fun coverCandidates(
    primary: Any?,
    fallbacks: List<Any?>,
): List<Any> = buildList {
    if (primary != null) add(primary)
    fallbacks.forEach { candidate ->
        if (candidate != null && none { it == candidate }) {
            add(candidate)
        }
    }
}
