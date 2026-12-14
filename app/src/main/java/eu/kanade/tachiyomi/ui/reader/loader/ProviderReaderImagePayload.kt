package eu.kanade.tachiyomi.ui.reader.loader

import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/**
 * Bounded format recognition at the transfer boundary. Never allocate a bitmap
 * here: full decode and pixel presentation remain the responsibility of Reader.
 */
internal object ProviderReaderImagePayload {

    /**
     * PNG and WebP have explicit container boundaries. Validate those as well
     * as the signature without allocating a decoded bitmap. Other supported
     * formats still rely on the presentation decoder after signature checking.
     */
    fun hasValidContainer(file: File): Boolean = RandomAccessFile(file, "r").use { input ->
        val header = ByteArray(minOf(64L, input.length()).toInt())
        input.readFully(header)
        if (!hasRecognizedHeader(header)) return@use false
        when {
            header.size >= 8 && header[0] == 0x89.toByte() && header[1] == 0x50.toByte() ->
                hasValidPngChunks(input)
            header.size >= 16 && header.copyOfRange(0, 4).decodeToString() == "RIFF" ->
                hasValidWebpChunks(input)
            else -> true
        }
    }

    private fun hasValidPngChunks(input: RandomAccessFile): Boolean {
        input.seek(8)
        val buffer = ByteArray(8192)
        var seenHeader = false
        var seenData = false
        repeat(MAX_CONTAINER_CHUNKS) {
            if (input.length() - input.filePointer < 12) return false
            val size = input.readInt().toLong() and 0xffffffffL
            val kind = input.readInt()
            if (size > input.length() - input.filePointer - 4) return false
            if (!seenHeader && (kind != PNG_IHDR || size != 13L)) return false
            if (seenHeader && kind == PNG_IHDR) return false
            val crc = CRC32()
            for (shift in 24 downTo 0 step 8) {
                crc.update((kind ushr shift) and 0xff)
            }
            var remaining = size
            while (remaining > 0) {
                val count = minOf(remaining, buffer.size.toLong()).toInt()
                input.readFully(buffer, 0, count)
                crc.update(buffer, 0, count)
                remaining -= count
            }
            val expected = input.readInt().toLong() and 0xffffffffL
            if (expected != crc.value) return false
            when (kind) {
                PNG_IHDR -> seenHeader = true
                PNG_IDAT -> seenData = seenData || size > 0
                PNG_IEND -> return seenHeader && seenData && size == 0L && input.filePointer == input.length()
            }
        }
        return false
    }

    private fun hasValidWebpChunks(input: RandomAccessFile): Boolean {
        input.seek(4)
        val size = readLittleEndianUInt(input)
        val end = 8L + size
        if (end != input.length() || size < 12) return false
        input.seek(12)
        var seenImage = false
        repeat(MAX_CONTAINER_CHUNKS) {
            if (input.filePointer == end) return seenImage
            if (end - input.filePointer < 8) return false
            val kind = input.readInt()
            val chunkSize = readLittleEndianUInt(input)
            val padded = chunkSize + (chunkSize and 1L)
            if (padded > end - input.filePointer) return false
            when (kind) {
                WEBP_VP8, WEBP_VP8L, WEBP_ANMF -> if (chunkSize > 0) seenImage = true
            }
            input.seek(input.filePointer + padded)
        }
        return false
    }

    private fun readLittleEndianUInt(input: RandomAccessFile): Long =
        Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL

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
        ) {
            return true
        }
        if (bytes.size >= 13 && (ascii(0, "GIF87a") || ascii(0, "GIF89a"))) return true
        if (bytes.size >= 16 && ascii(0, "RIFF") && ascii(8, "WEBP") &&
            (ascii(12, "VP8 ") || ascii(12, "VP8L") || ascii(12, "VP8X"))
        ) {
            return true
        }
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
        val brands = setOf(
            "avif", "avis", "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", "mif1", "msf1",
        )
        if (brands.any { ascii(8, it) }) return true
        val limit = minOf(boxSize, bytes.size.toLong()).toInt()
        return (16 until (limit - 3) step 4).any { offset -> brands.any { ascii(offset, it) } }
    }

    private const val MAX_CONTAINER_CHUNKS = 16_384
    private const val PNG_IHDR = 0x49484452
    private const val PNG_IDAT = 0x49444154
    private const val PNG_IEND = 0x49454e44
    private const val WEBP_VP8 = 0x56503820
    private const val WEBP_VP8L = 0x5650384c
    private const val WEBP_ANMF = 0x414e4d46
}
