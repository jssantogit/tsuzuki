package eu.kanade.tachiyomi.data.tsuzuki.collections

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import tachiyomi.domain.tsuzuki.collections.model.isCollectionArtworkId
import java.io.DataInputStream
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
        require(bounds.outMimeType in setOf("image/jpeg", "image/png", "image/webp", "image/gif"))
        require(bounds.outWidth in 1..MAX_SIDE && bounds.outHeight in 1..MAX_SIDE)
        if (bounds.outMimeType == "image/gif") validateGifStructure(file)
        val options = BitmapFactory.Options().apply { inSampleSize = 8 }
        val bitmap = requireNotNull(BitmapFactory.decodeFile(file.path, options))
        bitmap.recycle()
    }

    private companion object {
        const val MAX_BYTES = 8L * 1024 * 1024
        const val MAX_SIDE = 4096
    }
}

/** Detect the format from bytes, not the picker MIME or the extensionless stored filename. */
internal fun isCollectionGif(file: File): Boolean = runCatching {
    DataInputStream(file.inputStream().buffered()).use { input ->
        val header = ByteArray(6)
        input.readFully(header)
        String(header, Charsets.US_ASCII) in setOf("GIF87a", "GIF89a")
    }
}.getOrDefault(false)

/** Reject incomplete blocks and out-of-canvas frames before publishing the original bytes. */
private fun validateGifStructure(file: File) {
    require(isCollectionGif(file))
    DataInputStream(file.inputStream().buffered()).use { input ->
        fun unsignedShortLe(): Int = input.readUnsignedByte() or (input.readUnsignedByte() shl 8)
        fun skipBlocks() {
            while (true) {
                val size = input.readUnsignedByte()
                if (size == 0) return
                input.skipExactly(size)
            }
        }
        fun skipColorTable(packed: Int) {
            if (packed and 0x80 != 0) input.skipExactly(3 * (2 shl (packed and 7)))
        }
        input.skipExactly(6)
        val width = unsignedShortLe()
        val height = unsignedShortLe()
        val packed = input.readUnsignedByte()
        input.skipExactly(2)
        skipColorTable(packed)
        var frames = 0
        while (true) {
            when (input.readUnsignedByte()) {
                0x21 -> {
                    input.readUnsignedByte()
                    skipBlocks()
                }
                0x2c -> {
                    val left = unsignedShortLe()
                    val top = unsignedShortLe()
                    val frameWidth = unsignedShortLe()
                    val frameHeight = unsignedShortLe()
                    require(frameWidth > 0 && frameHeight > 0)
                    require(left + frameWidth <= width && top + frameHeight <= height)
                    skipColorTable(input.readUnsignedByte())
                    require(input.readUnsignedByte() in 2..8)
                    skipBlocks()
                    frames++
                }
                0x3b -> {
                    require(frames > 0)
                    return
                }
                else -> error("Invalid GIF block")
            }
        }
    }
}

private fun DataInputStream.skipExactly(count: Int) {
    var remaining = count
    while (remaining > 0) {
        val skipped = skipBytes(remaining)
        if (skipped == 0) {
            readUnsignedByte()
            remaining--
        } else {
            remaining -= skipped
        }
    }
}
