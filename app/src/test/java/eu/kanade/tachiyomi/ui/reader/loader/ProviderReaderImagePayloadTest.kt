package eu.kanade.tachiyomi.ui.reader.loader

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.Base64

class ProviderReaderImagePayloadTest {

    @Test
    fun `accepts common image containers independently of MIME type`() {
        val png = ByteArray(33).apply {
            byteArrayOf(
                0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
                0, 0, 0, 13, 0x49, 0x48, 0x44, 0x52,
            ).copyInto(this)
        }
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 0, 0, 0, 0)
        val gif = "GIF89a".encodeToByteArray() + ByteArray(7)
        val webp = "RIFF".encodeToByteArray() + ByteArray(4) + "WEBPVP8X".encodeToByteArray()
        val jxl = byteArrayOf(0xff.toByte(), 0x0a) + ByteArray(6)
        val jp2 = byteArrayOf(0, 0, 0, 12, 0x6a, 0x50, 0x20, 0x20, 0x0d, 0x0a, 0x87.toByte(), 0x0a)
        for (header in listOf(png, jpeg, gif, webp, jxl, jp2)) {
            ProviderReaderImagePayload.hasRecognizedHeader(header) shouldBe true
        }
    }

    @Test
    fun `recognizes image brands but not generic media containers`() {
        fun ftyp(major: String, compatible: String): ByteArray =
            byteArrayOf(0, 0, 0, 20) + "ftyp".encodeToByteArray() +
                major.encodeToByteArray() + ByteArray(4) + compatible.encodeToByteArray()

        ProviderReaderImagePayload.hasRecognizedHeader(ftyp("avif", "mif1")) shouldBe true
        ProviderReaderImagePayload.hasRecognizedHeader(ftyp("isom", "avif")) shouldBe true
        ProviderReaderImagePayload.hasRecognizedHeader(ftyp("heic", "mif1")) shouldBe true
        ProviderReaderImagePayload.hasRecognizedHeader(ftyp("isom", "mp42")) shouldBe false
    }

    @Test
    fun `rejects invalid short and non-image payloads`() {
        val invalid = listOf(
            byteArrayOf(),
            byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte()),
            "GIF89a".encodeToByteArray(),
            "RIFF0000WAVEfmt ".encodeToByteArray(),
            "not an image".encodeToByteArray(),
            "<html>error</html>".encodeToByteArray(),
            """{"error":true}""".encodeToByteArray(),
        )
        for (header in invalid) {
            ProviderReaderImagePayload.hasRecognizedHeader(header) shouldBe false
        }
    }

    @TempDir
    lateinit var tempDir: File

    @Test
    fun `PNG container requires valid checksums and terminal image chunk`() {
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4//8/AAX+Av4N70a4AAAAAElFTkSuQmCC",
        )
        val file = File(tempDir, "page.png")
        file.writeBytes(png)
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe true

        val corrupt = png.copyOf().apply { this[45] = (this[45].toInt() xor 1).toByte() }
        file.writeBytes(corrupt)
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false

        file.writeBytes(png.copyOf(png.size - 12))
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false

        file.writeBytes(png + byteArrayOf(0))
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false
    }

    @Test
    fun `container traversal propagates cancellation rather than invalid-image status`() {
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4//8/AAX+Av4N70a4AAAAAElFTkSuQmCC",
        )
        val file = File(tempDir, "cancelled.png").apply { writeBytes(png) }
        var checks = 0
        assertThrows<CancellationException> {
            ProviderReaderImagePayload.hasValidContainer(file) {
                if (++checks == 3) throw CancellationException("fixture cancellation")
            }
        }
        checks shouldBe 3
        // The interrupted validation closes its file and does not poison retry.
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe true
    }

    @Test
    fun `PNG checks image header semantics even when checksum is valid`() {
        val png = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4//8/AAX+Av4N70a4AAAAAElFTkSuQmCC",
        )
        val file = File(tempDir, "invalid-header.png")
        for ((offset, value) in listOf(19 to 0, 23 to 0, 24 to 1, 25 to 5, 26 to 1, 27 to 1, 28 to 2)) {
            val invalid = png.copyOf().apply { this[offset] = value.toByte() }
            val crc = java.util.zip.CRC32().apply { update(invalid, 12, 17) }.value
            java.nio.ByteBuffer.wrap(invalid, 29, 4).putInt(crc.toInt())
            file.writeBytes(invalid)
            ProviderReaderImagePayload.hasValidContainer(file) shouldBe false
        }
    }

    @Test
    fun `JPEG container requires frame scan and terminal marker`() {
        val baseline = Base64.getDecoder().decode(
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////2wBDAf//////////////////////////////////////////////////////////////////////////////////////wAARCAABAAEDASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAX/xAAUEAEAAAAAAAAAAAAAAAAAAAAA/9oADAMBAAIQAxAAAAF//8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABBQJ//8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAgBAwEBPwF//8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAgBAgEBPwF//8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQAGPwJ//8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABPyF//9k=",
        )
        val progressive = Base64.getDecoder().decode(
            "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBQYFBAYGBQYHBwYIChAKCgkJChQODwwQFxQYGBcUFhYaHSUfGhsjHBYWICwgIyYnKSopGR8tMC0oKSj/2wBDAQcHBwoIChMKChMoGhYaKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCj/wgARCAACAAIDASIAAhEBAxEB/8QAFQABAQAAAAAAAAAAAAAAAAAAAAX/xAAVAQEBAAAAAAAAAAAAAAAAAAAEBv/aAAwDAQACEAMQAAABiCkb/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABBQJ//8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAgBAwEBPwF//8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAgBAgEBPwF//8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQAGPwJ//8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABPyF//9oADAMBAAIAAwAAABDz/8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAAgBAwEBPxB//8QAFBEBAAAAAAAAAAAAAAAAAAAAAP/aAgBAgEBPxB//8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABPxB//9k=",
        )
        val file = File(tempDir, "page.jpg")
        for (jpeg in listOf(baseline, progressive)) {
            file.writeBytes(jpeg)
            ProviderReaderImagePayload.hasValidContainer(file) shouldBe true

            file.writeBytes(jpeg.copyOf(jpeg.size - 2))
            ProviderReaderImagePayload.hasValidContainer(file) shouldBe false

            file.writeBytes(jpeg + byteArrayOf(0))
            ProviderReaderImagePayload.hasValidContainer(file) shouldBe false
        }
    }

    @Test
    fun `JPEG entropy markers may span the read buffer boundary`() {
        // Structural fixture only: one frame and one scan, not a pixel decode.
        val header = byteArrayOf(
            0xff.toByte(), 0xd8.toByte(),
            0xff.toByte(), 0xc0.toByte(), 0, 11, 8, 0, 1, 0, 1, 1, 1, 0x11, 0,
            0xff.toByte(), 0xda.toByte(), 0, 8, 1, 1, 0, 0, 63, 0,
        )
        val file = File(tempDir, "buffered.jpg")
        val entropy = ByteArray(8191) { 1 }
        val stuffed = byteArrayOf(0xff.toByte(), 0, 1)
        val end = byteArrayOf(0xff.toByte(), 0xd9.toByte())

        file.writeBytes(header + entropy + end)
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe true

        file.writeBytes(header + entropy + stuffed + end)
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe true

        file.writeBytes(header + entropy + byteArrayOf(0xff.toByte()))
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false
    }

    @Test
    fun `GIF container requires image data and terminal trailer`() {
        val gif = Base64.getDecoder().decode(
            "R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7",
        )
        val file = File(tempDir, "page.gif")
        file.writeBytes(gif)
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe true

        file.writeBytes(gif.copyOf(gif.size - 1))
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false

        file.writeBytes(gif.copyOfRange(0, 13))
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false

        file.writeBytes(gif + byteArrayOf(0))
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false
    }

    @Test
    fun `WebP container rejects truncated and inconsistent chunk sizes`() {
        val fixtures = listOf(
            // Real 2x2 lossless, lossy and animated WebP images.
            "UklGRhwAAABXRUJQVlA4TA8AAAAvAUAAAAcQ/Y/+ByKi/wEA",
            "UklGRjwAAABXRUJQVlA4IDAAAADQAQCdASoCAAIAAUAmJaACdLoB+AADsAD+8ut//NgVzXPv9//S4P0uD9Lg/9KQAAA=",
            "UklGRoQAAABXRUJQVlA4WAoAAAACAAAAAQAAAQAAQU5JTQYAAAAAAAAAAABBTk1GKAAAAAAAAAAAAAEAAAEAAGQAAAJWUDhMDwAAAC8BQAAABxD9j/4HIqL/AQBBTk1GKAAAAAAAAAAAAAEAAAEAAGQAAABWUDhMDwAAAC8BQAAABxDR//4HIqL/AQA=",
        ).map { Base64.getDecoder().decode(it) }
        val file = File(tempDir, "page.webp")
        for (webp in fixtures) {
            file.writeBytes(webp)
            ProviderReaderImagePayload.hasValidContainer(file) shouldBe true

            file.writeBytes(webp.copyOf(webp.size - 1))
            ProviderReaderImagePayload.hasValidContainer(file) shouldBe false

            file.writeBytes(webp.copyOf().apply { this[16] = 127 })
            ProviderReaderImagePayload.hasValidContainer(file) shouldBe false
        }

        // RIFF and VP8L lengths alone are not proof of an image header.
        file.writeBytes(
            "RIFF".encodeToByteArray() + byteArrayOf(14, 0, 0, 0) +
                "WEBPVP8L".encodeToByteArray() + byteArrayOf(1, 0, 0, 0, 0x2f, 0),
        )
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false

        file.writeBytes(fixtures[0].copyOf().apply { this[20] = 0 })
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false

        // The ANMF chunk contains an actual image subchunk, not arbitrary bytes.
        val animated = fixtures[2].copyOf()
        val marker = "VP8L".encodeToByteArray()
        val frameImage = (0..animated.size - marker.size).first { index ->
            animated.copyOfRange(index, index + marker.size).contentEquals(marker)
        }
        animated[frameImage + 8] = 0
        file.writeBytes(animated)
        ProviderReaderImagePayload.hasValidContainer(file) shouldBe false
    }
}
