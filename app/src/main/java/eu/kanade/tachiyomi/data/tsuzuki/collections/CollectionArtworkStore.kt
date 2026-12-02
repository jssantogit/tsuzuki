package eu.kanade.tachiyomi.data.tsuzuki.collections

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import tachiyomi.domain.tsuzuki.collections.model.isCollectionArtworkId
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** User-owned artwork lives in filesDir, never in the evictable image cache. */
internal class CollectionArtworkStore(private val context: Context) {
    private val root = File(context.filesDir, "collection-artwork")

    fun fileFor(assetId: String?): File? {
        if (assetId == null || !isCollectionArtworkId(assetId)) return null
        return File(root, assetId).takeIf(File::isFile)
    }

    suspend fun importImage(uri: Uri): String = withContext(Dispatchers.IO) {
        check(root.isDirectory || root.mkdirs())
        val temporary = File.createTempFile("import-", ".pending", root)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = requireNotNull(context.contentResolver.openInputStream(uri))
            input.use { source ->
                FileOutputStream(temporary).use { target ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val count = source.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_BYTES)
                        digest.update(buffer, 0, count)
                        target.write(buffer, 0, count)
                    }
                    require(total > 0)
                    target.fd.sync()
                }
            }
            validateImage(temporary)
            coroutineContext.ensureActive()
            val id = digest.digest().joinToString("") { "%02x".format(it) }
            val target = File(root, id)
            if (!target.isFile) {
                check(temporary.renameTo(target) || target.isFile)
            }
            id
        } finally {
            temporary.delete()
        }
    }

    private fun validateImage(file: File) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        require(bounds.outMimeType in setOf("image/jpeg", "image/png", "image/webp"))
        require(bounds.outWidth in 1..MAX_SIDE && bounds.outHeight in 1..MAX_SIDE)
        val options = BitmapFactory.Options().apply { inSampleSize = 8 }
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path, options))
        bitmap.recycle()
    }

    private companion object {
        const val MAX_BYTES = 8L * 1024 * 1024
        const val MAX_SIDE = 4096
    }
}
