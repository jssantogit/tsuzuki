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
     * Validate the common PNG, WebP, JPEG and GIF containers without allocating
     * a decoded bitmap. Other recognized formats still rely on the presentation
     * decoder after signature checking.
     */
    fun hasValidContainer(
        file: File,
        checkActive: () -> Unit = {},
    ): Boolean = RandomAccessFile(file, "r").use { input ->
        checkActive()
        val header = ByteArray(minOf(64L, input.length()).toInt())
        input.readFully(header)
        if (!hasRecognizedHeader(header)) return@use false
        when {
            header.size >= 8 && header[0] == 0x89.toByte() && header[1] == 0x50.toByte() ->
                hasValidPngChunks(input, checkActive)
            header.size >= 16 && header.copyOfRange(0, 4).decodeToString() == "RIFF" ->
                hasValidWebpChunks(input, checkActive)
            header.size >= 8 && header[0] == 0xff.toByte() && header[1] == 0xd8.toByte() ->
                hasValidJpegSegments(input, checkActive)
            header.size >= 13 &&
                (
                    header.copyOfRange(0, 6).decodeToString() == "GIF87a" ||
                        header.copyOfRange(0, 6).decodeToString() == "GIF89a"
                    )
            -> hasValidGifBlocks(input, checkActive)
            else -> true
        }
    }

    private fun hasValidPngChunks(input: RandomAccessFile, checkActive: () -> Unit): Boolean {
        input.seek(8)
        val buffer = ByteArray(8192)
        var seenHeader = false
        var seenData = false
        var seenDataChunk = false
        var seenPalette = false
        var endedData = false
        var colorType = -1
        repeat(MAX_CONTAINER_CHUNKS) {
            checkActive()
            if (input.length() - input.filePointer < 12) return false
            val size = input.readInt().toLong() and 0xffffffffL
            val kind = input.readInt()
            if (size > input.length() - input.filePointer - 4) return false
            if (!seenHeader && (kind != PNG_IHDR || size != 13L)) return false
            if (seenHeader && kind == PNG_IHDR) return false
            if (kind == PNG_IHDR) {
                val start = input.filePointer
                val width = input.readInt()
                val height = input.readInt()
                val bitDepth = input.readUnsignedByte()
                colorType = input.readUnsignedByte()
                val compression = input.readUnsignedByte()
                val filter = input.readUnsignedByte()
                val interlace = input.readUnsignedByte()
                if (width <= 0 || height <= 0 || compression != 0 || filter != 0 || interlace !in 0..1 ||
                    !validPngBitDepth(colorType, bitDepth)
                ) {
                    return false
                }
                input.seek(start)
            }
            if (kind == PNG_PLTE) {
                if (seenPalette || seenDataChunk || colorType == 0 || colorType == 4 ||
                    size !in 3L..768L || size % 3 != 0L
                ) {
                    return false
                }
                seenPalette = true
            }
            if (kind == PNG_IDAT && (endedData || (colorType == 3 && !seenPalette))) return false
            if (seenDataChunk && kind != PNG_IDAT) endedData = true
            if (kind == PNG_IDAT) seenDataChunk = true
            val crc = CRC32()
            for (shift in 24 downTo 0 step 8) {
                crc.update((kind ushr shift) and 0xff)
            }
            var remaining = size
            while (remaining > 0) {
                checkActive()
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

    private fun validPngBitDepth(colorType: Int, bitDepth: Int): Boolean = when (colorType) {
        0 -> bitDepth in setOf(1, 2, 4, 8, 16)
        2, 4, 6 -> bitDepth in setOf(8, 16)
        3 -> bitDepth in setOf(1, 2, 4, 8)
        else -> false
    }

    private fun hasValidWebpChunks(input: RandomAccessFile, checkActive: () -> Unit): Boolean {
        input.seek(4)
        val size = readLittleEndianUInt(input)
        val end = 8L + size
        if (end != input.length() || size < 12) return false
        input.seek(12)
        var seenImage = false
        repeat(MAX_CONTAINER_CHUNKS) {
            checkActive()
            if (input.filePointer == end) return seenImage
            if (end - input.filePointer < 8) return false
            val kind = input.readInt()
            val chunkSize = readLittleEndianUInt(input)
            val padded = chunkSize + (chunkSize and 1L)
            if (padded > end - input.filePointer) return false
            val payloadStart = input.filePointer
            when (kind) {
                WEBP_VP8, WEBP_VP8L -> {
                    if (!hasValidWebpImageHeader(input, kind, chunkSize)) return false
                    seenImage = true
                }
                WEBP_ANMF -> {
                    if (!hasValidWebpFrame(input, chunkSize, checkActive)) return false
                    seenImage = true
                }
                WEBP_VP8X -> if (chunkSize != 10L) return false
            }
            input.seek(payloadStart + padded)
        }
        return false
    }

    private fun hasValidWebpImageHeader(input: RandomAccessFile, kind: Int, size: Long): Boolean {
        return when (kind) {
            WEBP_VP8 -> {
                if (size <= 10L) return false
                val frameTag = input.readUnsignedByte()
                input.readUnsignedByte()
                input.readUnsignedByte()
                // A still WebP VP8 image starts with a keyframe and its start code.
                if (frameTag and 1 != 0 ||
                    input.readUnsignedByte() != 0x9d ||
                    input.readUnsignedByte() != 0x01 ||
                    input.readUnsignedByte() != 0x2a
                ) {
                    return false
                }
                val width = readLittleEndianUnsignedShort(input) and 0x3fff
                val height = readLittleEndianUnsignedShort(input) and 0x3fff
                width > 0 && height > 0
            }
            WEBP_VP8L -> {
                if (size <= 5L || input.readUnsignedByte() != 0x2f) return false
                // VP8L's three version bits must be zero.
                readLittleEndianUInt(input) ushr 29 == 0L
            }
            else -> false
        }
    }

    private fun hasValidWebpFrame(input: RandomAccessFile, size: Long, checkActive: () -> Unit): Boolean {
        if (size < 24L) return false
        val end = input.filePointer + size
        input.seek(input.filePointer + 16L)
        var seenImage = false
        repeat(MAX_CONTAINER_CHUNKS) {
            checkActive()
            if (input.filePointer == end) return seenImage
            if (end - input.filePointer < 8L) return false
            val kind = input.readInt()
            val chunkSize = readLittleEndianUInt(input)
            val padded = chunkSize + (chunkSize and 1L)
            val start = input.filePointer
            if (padded > end - start) return false
            if (kind == WEBP_VP8 || kind == WEBP_VP8L) {
                if (seenImage || !hasValidWebpImageHeader(input, kind, chunkSize)) return false
                seenImage = true
            }
            input.seek(start + padded)
        }
        return false
    }

    private fun hasValidJpegSegments(input: RandomAccessFile, checkActive: () -> Unit): Boolean {
        val length = input.length()
        if (length < 4) return false
        input.seek(0)
        if (input.readUnsignedByte() != 0xff || input.readUnsignedByte() != 0xd8) return false
        val scanBuffer = ByteArray(8192)
        var hasFrame = false
        var hasScan = false
        var segmentCount = 0
        while (input.filePointer < length && segmentCount++ < MAX_CONTAINER_CHUNKS) {
            checkActive()
            if (input.readUnsignedByte() != 0xff || input.filePointer >= length) return false
            var marker = input.readUnsignedByte()
            while (marker == 0xff) {
                if (input.filePointer >= length) return false
                marker = input.readUnsignedByte()
            }
            if (marker == 0x00) return false
            when {
                marker == JPEG_EOI -> return hasFrame && hasScan && input.filePointer == length
                marker == JPEG_SOI -> return false
                marker == JPEG_TEM || marker in JPEG_RST0..JPEG_RST7 -> continue
                else -> {
                    if (length - input.filePointer < 2) return false
                    val segmentLength = input.readUnsignedShort()
                    if (segmentLength < 2 || (segmentLength - 2).toLong() > length - input.filePointer) return false
                    val payloadStart = input.filePointer
                    val payloadLength = segmentLength - 2
                    if (marker in JPEG_SOF_MARKERS) {
                        if (payloadLength < 6) return false
                        val precision = input.readUnsignedByte()
                        val height = input.readUnsignedShort()
                        val width = input.readUnsignedShort()
                        val components = input.readUnsignedByte()
                        if (
                            precision !in 1..16 ||
                            width == 0 ||
                            height == 0 ||
                            components == 0 ||
                            payloadLength < 6 + components * 3
                        ) {
                            return false
                        }
                        hasFrame = true
                    }
                    if (marker == JPEG_SOS) {
                        if (!hasFrame || payloadLength < 6) return false
                        val components = input.readUnsignedByte()
                        if (components == 0 || payloadLength < 4 + components * 2) return false
                        input.seek(payloadStart + payloadLength)
                        if (!skipJpegEntropyData(input, scanBuffer, checkActive)) return false
                        hasScan = true
                    } else {
                        input.seek(payloadStart + payloadLength)
                    }
                }
            }
        }
        return false
    }

    // Read entropy bytes in blocks instead of issuing a file read for each byte.
    // Keep the first marker prefix across buffer boundaries and rewind to it
    // so the outer segment parser can process the next marker normally.
    private fun skipJpegEntropyData(input: RandomAccessFile, buffer: ByteArray, checkActive: () -> Unit): Boolean {
        var sawEntropyData = false
        var markerStart = -1L
        while (input.filePointer < input.length()) {
            checkActive()
            val blockStart = input.filePointer
            val count = input.read(buffer)
            if (count <= 0) return false
            for (index in 0 until count) {
                val value = buffer[index].toInt() and 0xff
                if (markerStart < 0L) {
                    if (value == 0xff) {
                        markerStart = blockStart + index
                    } else {
                        sawEntropyData = true
                    }
                } else if (value != 0xff) {
                    if (value == 0x00 || value in JPEG_RST0..JPEG_RST7) {
                        sawEntropyData = true
                        markerStart = -1L
                    } else {
                        input.seek(markerStart)
                        return sawEntropyData
                    }
                }
            }
        }
        return false
    }

    private fun hasValidGifBlocks(input: RandomAccessFile, checkActive: () -> Unit): Boolean {
        if (input.length() < 14) return false
        input.seek(6)
        val screenWidth = readLittleEndianUnsignedShort(input)
        val screenHeight = readLittleEndianUnsignedShort(input)
        val screenFlags = input.readUnsignedByte()
        input.readUnsignedByte()
        input.readUnsignedByte()
        if (screenWidth == 0 || screenHeight == 0) return false
        if (screenFlags and GIF_GLOBAL_COLOR_TABLE != 0) {
            val entries = 1 shl ((screenFlags and GIF_COLOR_TABLE_SIZE_MASK) + 1)
            if (!skipBytes(input, entries * 3L)) return false
        }

        var hasImage = false
        var blockCount = 0
        while (input.filePointer < input.length() && blockCount++ < MAX_CONTAINER_CHUNKS) {
            checkActive()
            when (input.readUnsignedByte()) {
                GIF_TRAILER -> return hasImage && input.filePointer == input.length()
                GIF_EXTENSION -> {
                    if (input.filePointer >= input.length()) return false
                    val label = input.readUnsignedByte()
                    if (label == GIF_PLAIN_TEXT_EXTENSION) {
                        if (input.filePointer >= input.length()) return false
                        val headerSize = input.readUnsignedByte()
                        if (headerSize != GIF_PLAIN_TEXT_HEADER_SIZE || !skipBytes(input, headerSize.toLong())) {
                            return false
                        }
                    }
                    if (!skipGifSubBlocks(input, requireData = false, checkActive = checkActive)) return false
                }
                GIF_IMAGE_DESCRIPTOR -> {
                    if (input.length() - input.filePointer < GIF_IMAGE_DESCRIPTOR_SIZE) return false
                    input.readUnsignedShort()
                    input.readUnsignedShort()
                    val imageWidth = readLittleEndianUnsignedShort(input)
                    val imageHeight = readLittleEndianUnsignedShort(input)
                    val imageFlags = input.readUnsignedByte()
                    if (imageWidth == 0 || imageHeight == 0) return false
                    if (imageFlags and GIF_LOCAL_COLOR_TABLE != 0) {
                        val entries = 1 shl ((imageFlags and GIF_COLOR_TABLE_SIZE_MASK) + 1)
                        if (!skipBytes(input, entries * 3L)) return false
                    }
                    if (input.filePointer >= input.length()) return false
                    val minimumCodeSize = input.readUnsignedByte()
                    if (minimumCodeSize !in 1..8 ||
                        !skipGifSubBlocks(input, requireData = true, checkActive = checkActive)
                    ) {
                        return false
                    }
                    hasImage = true
                }
                else -> return false
            }
        }
        return false
    }

    private fun skipGifSubBlocks(input: RandomAccessFile, requireData: Boolean, checkActive: () -> Unit): Boolean {
        var hasData = false
        var blockCount = 0
        while (input.filePointer < input.length() && blockCount++ < MAX_CONTAINER_CHUNKS) {
            checkActive()
            val size = input.readUnsignedByte()
            if (size == 0) return !requireData || hasData
            if (!skipBytes(input, size.toLong())) return false
            hasData = true
        }
        return false
    }

    private fun skipBytes(input: RandomAccessFile, count: Long): Boolean {
        if (count < 0 || count > input.length() - input.filePointer) return false
        input.seek(input.filePointer + count)
        return true
    }

    private fun readLittleEndianUnsignedShort(input: RandomAccessFile): Int =
        input.readUnsignedByte() or (input.readUnsignedByte() shl 8)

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

    private const val MAX_CONTAINER_CHUNKS = 65_536
    private const val JPEG_SOI = 0xd8
    private const val JPEG_EOI = 0xd9
    private const val JPEG_TEM = 0x01
    private const val JPEG_SOS = 0xda
    private const val JPEG_RST0 = 0xd0
    private const val JPEG_RST7 = 0xd7
    private val JPEG_SOF_MARKERS = setOf(
        0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb, 0xcd, 0xce, 0xcf,
    )
    private const val GIF_EXTENSION = 0x21
    private const val GIF_IMAGE_DESCRIPTOR = 0x2c
    private const val GIF_TRAILER = 0x3b
    private const val GIF_PLAIN_TEXT_EXTENSION = 0x01
    private const val GIF_PLAIN_TEXT_HEADER_SIZE = 12
    private const val GIF_IMAGE_DESCRIPTOR_SIZE = 9
    private const val GIF_GLOBAL_COLOR_TABLE = 0x80
    private const val GIF_LOCAL_COLOR_TABLE = 0x80
    private const val GIF_COLOR_TABLE_SIZE_MASK = 0x07
    private const val PNG_IHDR = 0x49484452
    private const val PNG_PLTE = 0x504c5445
    private const val PNG_IDAT = 0x49444154
    private const val PNG_IEND = 0x49454e44
    private const val WEBP_VP8 = 0x56503820
    private const val WEBP_VP8L = 0x5650384c
    private const val WEBP_VP8X = 0x56503858
    private const val WEBP_ANMF = 0x414e4d46
}
