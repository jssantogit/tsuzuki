package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class ProviderAuthenticatedPayloadDecoderTest {
    private val owner = ProviderResourceOwner("org.example.reader", "invocation")
    private val resources = ProviderResourceStore()
    private val key = ByteArray(16) { it.toByte() }

    @Test
    fun `authenticated compressed bytes decode exact UTF8`() {
        val text = """{"data":[{"title":"Café 漫画"}]}"""
        val handle = put(encrypt(compress(text.encodeToByteArray())))
        ProviderAuthenticatedPayloadDecoder(owner, resources).decodeDeflatedUtf8(handle, key) shouldBe text
    }

    @Test
    fun `authentication and owner isolation fail before exposing plaintext`() {
        val frame = encrypt(compress("fixture".encodeToByteArray()))
        val handle = put(frame)
        val decoder = ProviderAuthenticatedPayloadDecoder(owner, resources)
        runCatching { decoder.decodeDeflatedUtf8(handle, ByteArray(16)) }.isFailure shouldBe true
        frame[frame.lastIndex] = (frame.last().toInt() xor 1).toByte()
        runCatching { decoder.decodeDeflatedUtf8(put(frame), key) }.isFailure shouldBe true
        runCatching { decoder.decodeDeflatedUtf8(put(byteArrayOf(1)), key) }.isFailure shouldBe true
        val foreign = ProviderAuthenticatedPayloadDecoder(owner.copy(invocationId = "other"), resources)
        val foreignFailure = runCatching { foreign.decodeDeflatedUtf8(handle, key) }.exceptionOrNull()
        (foreignFailure is ProviderResourceAccessException) shouldBe true
        val html = resources.put(owner, ProviderResourceKind.HTML, frame)
        runCatching { decoder.decodeDeflatedUtf8(html, key) }.isFailure shouldBe true
    }

    @Test
    fun `authenticated content still rejects bombs truncated streams trailing bytes and invalid text`() {
        val compressed = compress("x".repeat(4096).encodeToByteArray())
        val limited = ProviderAuthenticatedPayloadDecoder(owner, resources, maxOutputBytes = 32)
        runCatching { limited.decodeDeflatedUtf8(put(encrypt(compressed)), key) }.isFailure shouldBe true
        val decoder = ProviderAuthenticatedPayloadDecoder(owner, resources)
        val invalid = listOf(
            compressed.copyOf(compressed.size - 1),
            compressed + byteArrayOf(0),
            compress(byteArrayOf(-1)),
            "not-deflate".encodeToByteArray(),
        )
        invalid.forEach { data ->
            runCatching { decoder.decodeDeflatedUtf8(put(encrypt(data)), key) }.isFailure shouldBe true
        }
        val limitedInput = ProviderAuthenticatedPayloadDecoder(owner, resources, maxInputBytes = 28)
        runCatching { limitedInput.decodeDeflatedUtf8(put(encrypt(compressed)), key) }.isFailure shouldBe true
    }

    private fun put(bytes: ByteArray) = resources.put(owner, ProviderResourceKind.BINARY, bytes)

    private fun compress(bytes: ByteArray): ByteArray {
        val output = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
        try {
            DeflaterOutputStream(output, deflater).use { it.write(bytes) }
        } finally {
            deflater.end()
        }
        return output.toByteArray()
    }

    private fun encrypt(compressed: ByteArray): ByteArray {
        // Fixture-only material; not used for production requests.
        val nonce = ByteArray(12) { (it + 16).toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
        return nonce + cipher.doFinal(compressed)
    }
}
