package eu.kanade.tachiyomi.data.tsuzuki.collections

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
