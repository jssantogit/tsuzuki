package eu.kanade.tachiyomi.data.tsuzuki.collections

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import android.view.PixelCopy
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.asDrawable
import coil3.request.SuccessResult
import eu.kanade.presentation.manga.components.MangaCoverLoadEvent
import eu.kanade.presentation.tsuzuki.collections.CollectionArtworkImage
import eu.kanade.presentation.tsuzuki.collections.collectionGifRequest
import eu.kanade.tachiyomi.DefaultSkinValidationActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class CollectionArtworkStoreInstrumentedTest {

    @Test
    fun importSurvivesSourceRemovalAndStoreRecreation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("collection-cover-", ".png", context.cacheDir)
        val store = CollectionArtworkStore(context)
        var imported: File? = null
        try {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.rgb(123, 45, UUID.randomUUID().hashCode() and 255))
                source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
            val original = source.readBytes()
            val id = store.importImage(Uri.fromFile(source))
            imported = requireNotNull(store.fileFor(id))
            assertEquals(id, store.importImage(Uri.fromFile(source)))
            assertTrue(source.delete())
            val reopened = CollectionArtworkStore(context).fileFor(id)
            assertNotNull(reopened)
            assertTrue(original.contentEquals(requireNotNull(reopened).readBytes()))
            assertTrue(reopened.canonicalPath.startsWith(context.filesDir.canonicalPath + File.separator))
            assertFalse(reopened.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator))
        } finally {
            source.delete()
            imported?.delete()
        }
    }

    @Test
    fun gifRetainsOriginalAnimationAfterSourceRemoval() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("collection-gif-", ".bin", context.cacheDir)
        val store = CollectionArtworkStore(context)
        val loader = ImageLoader.Builder(context).build()
        var imported: File? = null
        try {
            val bytes = gifFixture()
            source.writeBytes(bytes)
            val id = store.importImage(Uri.fromFile(source))
            imported = requireNotNull(store.fileFor(id))
            assertEquals(id, store.importImage(Uri.fromFile(source)))
            assertTrue(source.delete())
            val reopened = requireNotNull(CollectionArtworkStore(context).fileFor(id))
            assertTrue(bytes.contentEquals(reopened.readBytes()))
            assertTrue(isCollectionGif(reopened))
            val animated = loader.execute(collectionGifRequest(context, reopened, true))
            assertTrue(animated is SuccessResult)
            val drawable = (animated as SuccessResult).image.asDrawable(context.resources)
            assertTrue("Visible GIF must decode to an animated drawable", drawable is Animatable)
            val still = loader.execute(collectionGifRequest(context, reopened, false))
            assertTrue(still is SuccessResult)
            assertFalse(
                "Offscreen GIF must decode to a still image",
                (still as SuccessResult).image.asDrawable(context.resources) is Animatable,
            )
        } finally {
            loader.shutdown()
            source.delete()
            imported?.delete()
        }
    }

    @Test
    fun rejectsGifTruncatedAfterFirstFrame() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("truncated-gif-", ".gif", context.cacheDir)
        try {
            val bytes = gifFixture()
            source.writeBytes(bytes.copyOf(bytes.size - 1))
            assertTrue(runCatching { CollectionArtworkStore(context).importImage(Uri.fromFile(source)) }.isFailure)
        } finally {
            source.delete()
        }
    }

    @Test
    fun visibleFolderArtworkRendersBothFramesAndStopsWhenScrolledAway() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val source = File.createTempFile("rendered-gif-", ".gif", context.cacheDir)
        var imported: File? = null
        var host: DefaultSkinValidationActivity? = null
        try {
            source.writeBytes(gifFixture())
            val store = CollectionArtworkStore(context)
            val id = store.importImage(Uri.fromFile(source))
            val file = requireNotNull(store.fileFor(id))
            imported = file
            assertTrue(source.delete())
            val activity = instrumentation.startActivitySync(
                Intent(context, DefaultSkinValidationActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as DefaultSkinValidationActivity
            host = activity
            val scroll = ScrollState(0)
            val bounds = AtomicReference(androidx.compose.ui.geometry.Rect.Zero)
            val successfulLoads = AtomicInteger()
            val onLoad: (MangaCoverLoadEvent) -> Unit = {
                if (it is MangaCoverLoadEvent.Succeeded) successfulLoads.incrementAndGet()
            }
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "animated-folder-cover") {
                    Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CollectionArtworkImage(
                                file = file,
                                modifier = Modifier.size(100.dp).onGloballyPositioned {
                                    bounds.set(it.boundsInWindow())
                                },
                                onLoadEvent = onLoad,
                            )
                        }
                        Spacer(Modifier.height(1600.dp))
                    }
                }
            }

            fun awaitCondition(message: String, condition: () -> Boolean) {
                val deadline = SystemClock.uptimeMillis() + 10_000
                while (SystemClock.uptimeMillis() < deadline) {
                    if (condition()) return
                    SystemClock.sleep(50)
                }
                assertTrue(message, condition())
            }

            fun assertBothFrames() {
                var red = false
                var blue = false
                val deadline = SystemClock.uptimeMillis() + 10_000
                while (SystemClock.uptimeMillis() < deadline && !(red && blue)) {
                    val visible = bounds.get()
                    if (visible.width > 1f && visible.height > 1f) {
                        val pixel = sampleWindowPixel(activity, visible.center.x.toInt(), visible.center.y.toInt())
                        if (pixel != null) {
                            red = red || (Color.red(pixel) > 200 && Color.blue(pixel) < 50)
                            blue = blue || (Color.blue(pixel) > 200 && Color.red(pixel) < 50)
                        }
                    }
                    SystemClock.sleep(90)
                }
                assertTrue("GIF must visibly render its red and blue frames", red && blue)
            }

            assertBothFrames()
            val loadsBeforeScroll = successfulLoads.get()
            instrumentation.runOnMainSync {
                scroll.dispatchRawDelta(scroll.maxValue.toFloat())
            }
            awaitCondition("Artwork must be clipped outside the viewport") {
                bounds.get().width <= 0f || bounds.get().height <= 0f
            }
            awaitCondition("Offscreen artwork must replace the animated request with a still request") {
                successfulLoads.get() > loadsBeforeScroll
            }
            instrumentation.runOnMainSync {
                scroll.dispatchRawDelta(-scroll.maxValue.toFloat())
            }
            assertBothFrames()
        } finally {
            host?.let { activity -> instrumentation.runOnMainSync { activity.finish() } }
            source.delete()
            imported?.delete()
        }
    }

    private fun sampleWindowPixel(activity: DefaultSkinValidationActivity, x: Int, y: Int): Int? {
        val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val finished = CountDownLatch(1)
        val result = AtomicInteger(PixelCopy.ERROR_UNKNOWN)
        PixelCopy.request(
            activity.window,
            Rect(x, y, x + 1, y + 1),
            pixel,
            {
                result.set(it)
                finished.countDown()
            },
            Handler(Looper.getMainLooper()),
        )
        return try {
            if (finished.await(2, TimeUnit.SECONDS) && result.get() == PixelCopy.SUCCESS) {
                pixel.getPixel(0, 0)
            } else {
                null
            }
        } finally {
            if (finished.count == 0L) pixel.recycle()
        }
    }

    private fun gifFixture(): ByteArray = Base64.decode(
        "R0lGODlhEAAQAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAIwAAACwAAAAAEAAQ" +
            "AAAIHQABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFgQEBACH5BAEjAAEALAAAAAAQABAAgQAA/wAAAAAA" +
            "AAAAAAgdAAEIHEiwoMGDCBMqXMiwocOHECNKnEixosWBAQEAOw==",
        Base64.DEFAULT,
    )

    @Test
    fun refusesInvalidImageAndPathLikeAssetIdentifier() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val source = File.createTempFile("invalid-cover-", ".png", context.cacheDir)
        try {
            source.writeText("not an image")
            val store = CollectionArtworkStore(context)
            assertTrue(runCatching { store.importImage(Uri.fromFile(source)) }.isFailure)
            assertNull(store.fileFor("../files"))
            assertNull(store.fileFor("content://example/image"))
        } finally {
            source.delete()
        }
    }
}
