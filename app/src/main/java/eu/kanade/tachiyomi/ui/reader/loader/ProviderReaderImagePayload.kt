package eu.kanade.tachiyomi.ui.reader.loader

import java.io.File

/**
 * Bounded format recognition at the transfer boundary. Never allocate a bitmap
 * here: full decode and pixel presentation remain the responsibility of Reader.
 */
internal object ProviderReaderImagePayload {

    fun hasRecognizedHeader(file: File): Boolean =
        file.inputStream().use { input ->
            val header = ByteArray(64)
            var count = 0
            while (count < header.size) {
                val read = input.read(header, count, header.size - count)
                if (read <= 0) break
                count += read
            }
            hasRecognizedHeader(header.copyOf(count))
        }

    fun hasRecognizedHeader(bytes: ByteArray): Boolean {
        fun matches(offset: Int, vararg signature: Int): Boolean =
            offset >= 0 && bytes.size >= offset + signature.size &&
                signature.indices.all { index -> (bytes[offset + index].toInt() and 0xff) == signature[index] }

        fun ascii(offset: Int, signature: String): Boolean =
            matches(offset, *signature.map { it.code }.toIntArray())

        // JPEG, PNG, GIF, WebP, raw JPEG XL, boxed JPEG XL, JPEG 2000.
        if (bytes.size >= 8 && matches(0, 0xff, 0xd8, 0xff)) return true
        if (bytes.size >= 33 && matches(0, 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) &&
            matches(8, 0, 0, 0, 13) && ascii(12, "IHDR")
        ) return true
        if (bytes.size >= 13 && (ascii(0, "GIF87a") || ascii(0, "GIF89a"))) return true
        if (bytes.size >= 16 && ascii(0, "RIFF") && ascii(8, "WEBP") &&
            (ascii(12, "VP8 ") || ascii(12, "VP8L") || ascii(12, "VP8X"))
        ) return true
        if (bytes.size >= 8 && matches(0, 0xff, 0x0a)) return true
        if (matches(0, 0, 0, 0, 12, 0x4a, 0x58, 0x4c, 0x20, 0x0d, 0x0a, 0x87, 0x0a)) return true
        if (matches(0, 0, 0, 0, 12, 0x6a, 0x50, 0x20, 0x20, 0x0d, 0x0a, 0x87, 0x0a)) return true
        if (matches(0, 0xff, 0x4f, 0xff, 0x51)) return true

        // AVIF and HEIF are ISO BMFF files. Inspect brands in the first ftyp
        // box only; do not treat arbitrary MP4 or other containers as images.
        if (bytes.size < 16 || !ascii(4, "ftyp")) return false
        val boxSize = (0..3).fold(0L) { value, index ->
            (value shl 8) or (bytes[index].toLong() and 0xff)
        }
        if (boxSize < 16) return false
        val brands = setOf("avif", "avis", "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", "mif1", "msf1")
        if (brands.any { ascii(8, it) }) return true
        val limit = minOf(boxSize, bytes.size.toLong()).toInt()
        return (16 until (limit - 3) step 4).any { offset -> brands.any { ascii(offset, it) } }
    }
}
